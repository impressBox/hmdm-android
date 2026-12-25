/*
 * Copyright (C) 2026 impressBox
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hmdm.launcher.impressbox.safemode;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.hmdm.launcher.BuildConfig;
import com.hmdm.launcher.Const;
import com.hmdm.launcher.impressbox.ElkLog;
import com.hmdm.launcher.impressbox.events.StructuredEvents;
import com.hmdm.launcher.util.CrashLoopProtection;
import com.hmdm.launcher.util.RemoteLogger;

import java.io.File;

/**
 * impressBox: Android side of {@link SafeModeGuard}, main process only (in the {@code :vpn} process nothing here is
 * installed or read, and the mode stays NORMAL). No method throws.
 */
public final class SafeMode {

    private static volatile SafeModeGuard guard;

    private SafeMode() {
    }

    /**
     * Called first thing in App.onCreate: reads the state and records uncaught exceptions from now on. MainActivity
     * later replaces the process's handler without calling this one, so its handler calls {@link #noteCrash}.
     */
    public static void install(Context context) {
        try {
            guard = new SafeModeGuard(new File(context.getFilesDir(), "impressbox/safemode/state.txt"),
                    BuildConfig.VERSION_CODE, SystemClock.elapsedRealtime());
            final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
                noteCrash();
                if (previous != null) {
                    previous.uncaughtException(thread, error);
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid());
                }
            });
            if (guard.clearLaunchFaults()) {
                CrashLoopProtection.clear(context);
            }
        } catch (Throwable e) {
            Log.w(Const.LOG_TAG, "Safe mode guard not installed: " + e);
        }
    }

    public static void noteCrash() {
        try {
            SafeModeGuard g = guard;
            if (g != null) {
                g.crash(SystemClock.elapsedRealtime());
            }
        } catch (Throwable ignored) {
            // the crash handling that called this must go on
        }
    }

    public static SafeModeGuard.Mode mode() {
        SafeModeGuard g = guard;
        return g == null ? SafeModeGuard.Mode.NORMAL : g.mode();
    }

    /**
     * Called after the modules of this start: reports safe mode, clears the count once the process has been stable,
     * and in SAFE or BARE runs {@code startAll} (which starts what is still off) after the back-off time, counted
     * across restarts.
     */
    public static void watch(Context context, Runnable startAll) {
        try {
            final SafeModeGuard g = guard;
            if (g == null) {
                return;
            }
            final Handler main = new Handler(Looper.getMainLooper());
            final Runnable stable = () -> {
                if (g.stable()) {
                    report(context, "recovered", g, null);
                }
            };
            main.postDelayed(stable, SafeModeGuard.STABLE_MS);
            long delay = g.retryDelayMs();
            if (delay < 0) {
                return;
            }
            report(context, g.mode() == SafeModeGuard.Mode.BARE ? "bare" : "safe", g, delay / 1000);
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    // ends itself once the retry has made the mode NORMAL
                    if (g.mode() != SafeModeGuard.Mode.NORMAL) {
                        g.waited(SystemClock.elapsedRealtime());
                        main.postDelayed(this, SafeModeGuard.SAVE_WAIT_MS);
                    }
                }
            }, SafeModeGuard.SAVE_WAIT_MS);
            main.postDelayed(() -> {
                g.retry(SystemClock.elapsedRealtime());
                report(context, "retry", g, null);
                main.postDelayed(stable, SafeModeGuard.STABLE_MS);
                startAll.run();
            }, delay);
        } catch (RuntimeException e) {
            Log.w(Const.LOG_TAG, "Safe mode watch failed: " + e);
        }
    }

    private static void report(Context context, String state, SafeModeGuard g, Long retryInSec) {
        try {
            com.hmdm.launcher.impressbox.events.EventSpec spec = StructuredEvents.safeMode(state, g.crashes(),
                    g.failedRetries(), retryInSec, BuildConfig.VERSION_CODE);
            RemoteLogger.log(context, Const.LOG_WARN, spec.message);
            ElkLog.event(context, spec);
        } catch (RuntimeException e) {
            Log.w(Const.LOG_TAG, "Safe mode report failed: " + e);
        }
    }
}
