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
package com.hmdm.launcher.impressbox.adb.fence;

import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.impressbox.ElkLog;
import com.hmdm.launcher.impressbox.LauncherTicker;
import com.hmdm.launcher.impressbox.ServerSettings;
import com.hmdm.launcher.impressbox.command.StateFiles;
import com.hmdm.launcher.impressbox.shell.AdbException;
import com.hmdm.launcher.impressbox.shell.ShellPrivilege;
import com.hmdm.launcher.impressbox.shell.ShellResult;
import com.hmdm.launcher.impressbox.shell.ShellRules;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Android side of the adbd port restriction (see {@link FenceRunner} for the logic and the gating): supplies the
 * settings, the facts and the shell runner, starts the triggers and sends the event. Thin on purpose: every decision
 * is in the pure classes. Main process only (the {@code :vpn} process asks for a run through
 * {@link #pokeFromVpnProcess}). With {@code adb_firewall} not set nothing here opens a socket or runs a command:
 * a run reads the setting and returns.
 *
 * <p>Triggers: BOOT_COMPLETED, the {@code :vpn} process start, a one-minute tick (no root unless a canary shows a
 * half gone), a connectivity change (including a VPN coming or going), and after an adbSession has opened adbd, before
 * the session is reported open ({@link #afterAdbd}). Every run is on the fence's own thread ({@link FenceWorker}), never
 * on the shared ticker thread or the main thread.
 */
public final class AndroidFence implements FenceRunner.Host {

    private static final String TAG = "AndroidFence";
    private static final String STATE_FILE = "impressbox/adb/fence-state.txt";
    public static final String ACTION_POKE = "com.hmdm.launcher.impressbox.adb.fence.POKE";
    public static final long TICK_MS = 60_000L;
    /**
     * The longest a session open waits for the fence. The wait is on the push thread, which carries every push message
     * (an HMDM reboot included), so it is short: a normal apply takes a few seconds. A run that is not done by then goes
     * on on the fence's own thread, the session is reported open with {@code fence: "pending"}, and the fence reports its
     * result itself ({@code launcher.adb.fence}). The cost of this choice is a window in which ADB is open and the fence is
     * not yet in place, instead of a push thread held for up to a minute.
     */
    public static final long AFTER_ADBD_WAIT_MS = 10_000L;
    /** A run on the worker thread that takes longer than this is taken as stuck and its thread is replaced. */
    public static final long RUN_TIMEOUT_MS = 120_000L;

    private static AndroidFence instance;

    private final Context context;
    private final FenceStore store;
    private final FenceRunner runner;
    private final FenceWorker worker = new FenceWorker("impressbox-fence", RUN_TIMEOUT_MS, SystemClock::elapsedRealtime);
    private final AtomicBoolean queued = new AtomicBoolean();
    /** Later "kiosk locked" calls (every lock) cost nothing, no file is touched on the main thread; re-armed if the write is dropped. */
    private final ProvisionedLatch provisioned = new ProvisionedLatch();
    private boolean started;

    private AndroidFence(Context context) {
        this.context = context;
        this.store = new FenceStore(new File(context.getFilesDir(), STATE_FILE));
        this.runner = new FenceRunner(this, store, new CanaryListeners(FenceRules.DEFAULT_CANARY_IN,
                FenceRules.DEFAULT_CANARY_LOCAL));
    }

    public static synchronized AndroidFence get(Context context) {
        if (instance == null) {
            instance = new AndroidFence(context.getApplicationContext());
        }
        return instance;
    }

    /** Main process, once: the one-minute tick, the connectivity callback and a first run. */
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        // the shared ticker thread only posts the tick: the run itself is on the fence's own thread
        LauncherTicker.shared().register("adbFence", TICK_MS, TICK_MS, this::tick);
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            // the default request asks for NOT_VPN networks only; without that capability a tunnel coming or going is seen too
            NetworkRequest request = new NetworkRequest.Builder()
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build();
            cm.registerNetworkCallback(request, new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    trigger(FenceRunner.Trigger.NETWORK);
                }

                @Override
                public void onLost(Network network) {
                    trigger(FenceRunner.Trigger.NETWORK);
                }
            });
        } catch (RuntimeException e) {
            Log.w(Const.LOG_TAG, TAG + ": no connectivity callback: " + e.getMessage());
        }
        trigger(FenceRunner.Trigger.START);
    }

    /** The tick: replaces a stuck worker thread, then posts the run. Cheap, so it is safe on the shared ticker thread. */
    private void tick() {
        if (worker.unstick()) {
            Log.w(Const.LOG_TAG, TAG + ": a run took longer than " + RUN_TIMEOUT_MS + " ms, its thread was replaced");
            queued.set(false);
            // a queued "provisioned" write may have been dropped with the old thread: the next lock call queues it again
            provisioned.rearm();
        }
        trigger(FenceRunner.Trigger.TICK);
    }

    /** Runs on the worker thread soon; a run already waiting covers this one. Never blocks. */
    public void trigger(final FenceRunner.Trigger why) {
        if (!queued.compareAndSet(false, true)) {
            return;
        }
        Future<?> f = worker.submit(() -> {
            queued.set(false);
            run(why);
        });
        if (f == null) {
            queued.set(false);
        }
    }

    private void run(FenceRunner.Trigger why) {
        try {
            runner.run(why);
        } catch (Throwable e) {
            Log.w(Const.LOG_TAG, TAG + ": " + why + " failed: " + e.getMessage());
        }
    }

    /**
     * After an adbSession has opened adbd (the port answers) and before the session is reported open: a run now, waited
     * for, at most {@link #AFTER_ADBD_WAIT_MS}. The route su goes through the local ADB client, so it can only work once
     * adbd answers: this run, not one before the open, is the one that can apply, and it looks at the local client afresh.
     * The run is on the fence's own thread, so the wait never holds anything but the caller. Returns true when the run
     * finished (also when the setting is off, where the run only reads it), false when it is still going or was refused:
     * the session is then reported with fence "pending".
     */
    public boolean afterAdbd() {
        Future<?> f = worker.submit(() -> run(FenceRunner.Trigger.SESSION));
        if (f == null) {
            return false;
        }
        try {
            f.get(AFTER_ADBD_WAIT_MS, TimeUnit.MILLISECONDS);
            return true;
        } catch (Exception e) {
            Log.w(Const.LOG_TAG, TAG + ": the run after the session opened adbd did not finish: "
                    + e.getClass().getSimpleName());
            return false;
        }
    }

    /** The kiosk has been locked: the box is provisioned, the fence may start. Main thread safe: the file is on the worker. */
    public void markProvisioned() {
        if (!provisioned.tryQueue()) {
            return;
        }
        Future<?> f = worker.submit(() -> {
            store.markProvisioned();
            provisioned.done();
            run(FenceRunner.Trigger.START);
        });
        if (f == null) {
            provisioned.rearm();
        }
    }

    /** The "adb.fence" object of the status snapshot; null while the fence is off and nothing was ever loaded. */
    public Map<String, Object> snapshot() {
        return runner.snapshot();
    }

    // static entry points for the hooks in the launcher's own classes

    public static void startIn(Context context) {
        try {
            get(context).start();
        } catch (RuntimeException e) {
            Log.w(Const.LOG_TAG, TAG + ": start failed: " + e.getMessage());
        }
    }

    public static void onBootCompleted(Context context) {
        try {
            get(context).trigger(FenceRunner.Trigger.BOOT);
        } catch (RuntimeException e) {
            Log.w(Const.LOG_TAG, TAG + ": boot trigger failed: " + e.getMessage());
        }
    }

    public static void onKioskLocked(Context context) {
        try {
            get(context).markProvisioned();
        } catch (RuntimeException e) {
            Log.w(Const.LOG_TAG, TAG + ": provisioned flag failed: " + e.getMessage());
        }
    }

    /** From the ":vpn" process: asks the main process (it starts it if needed) for a run. */
    public static void pokeFromVpnProcess(Context context) {
        try {
            Intent i = new Intent(ACTION_POKE);
            i.setClass(context, FenceTriggerReceiver.class);
            context.sendBroadcast(i);
        } catch (RuntimeException e) {
            Log.w(Const.LOG_TAG, TAG + ": vpn poke failed: " + e.getMessage());
        }
    }

    // ---- FenceRunner.Host

    @Override
    public FenceSettings settings() {
        return FenceSettings.read(name -> ServerSettings.get(context, name));
    }

    @Override
    public FenceController.Env env() {
        // both properties name an adbd port: the running one and the one that survives a reboot
        List<Integer> ports = new ArrayList<>(ShellRules.ports(ShellPrivilege.systemProperty("service.adb.tcp.port")));
        for (int p : ShellRules.ports(ShellPrivilege.systemProperty("persist.adb.tcp.port"))) {
            if (!ports.contains(p) && ports.size() < 4) {
                ports.add(p);
            }
        }
        return new FenceController.Env(ports, FenceRules.DEFAULT_CANARY_IN, FenceRules.DEFAULT_CANARY_LOCAL,
                android.os.Process.myUid());
    }

    @Override
    public long bootId() {
        long count = Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        if (count >= 0) {
            return count;
        }
        // no boot count: the boot instant, rounded so the clock stepping a little does not look like a new boot
        return (System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 600_000L;
    }

    @Override
    public long msSinceBoot() {
        return SystemClock.elapsedRealtime();
    }

    @Override
    public long nowMs() {
        return SystemClock.elapsedRealtime();
    }

    @Override
    public String[] procNetTables() {
        return new String[]{StateFiles.read(new File("/proc/net/tcp")), StateFiles.read(new File("/proc/net/tcp6"))};
    }

    @Override
    public ShellRunner shellRunner() {
        return (commandLine, timeoutMs) -> {
            try {
                ShellResult r = ShellPrivilege.get(context).shell().run(commandLine, (int) timeoutMs, 4096);
                return new ShellRunner.Result(r.exitCode == null ? -1 : r.exitCode, r.text(), r.timedOut);
            } catch (AdbException e) {
                return new ShellRunner.Result(255, "local adb: " + e.kind, false);
            }
        };
    }

    @Override
    public void freshLocalAdb() {
        try {
            ShellPrivilege.get(context).shell().probeNow();
        } catch (RuntimeException e) {
            Log.w(Const.LOG_TAG, TAG + ": fresh local ADB check failed: " + e.getMessage());
        }
    }

    @Override
    public CanaryResult connectLocal(int port) {
        try {
            return CanaryListeners.connectOnce(java.net.InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port, 1000);
        } catch (java.net.UnknownHostException e) {
            return CanaryResult.UNKNOWN;
        }
    }

    @Override
    public void report(FenceState state, Map<String, Object> payload) {
        String severity = state == FenceState.FAILED || state == FenceState.MISSING_DEFERRED ? "warn" : "info";
        ElkLog.event(context, FenceReport.EVENT_TYPE, severity, "adb fence: " + state.wire, payload);
    }
}
