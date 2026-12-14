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
package com.hmdm.launcher.impressbox;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Process;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.util.RemoteLogger;

/**
 * Android side of {@link EnrollmentIntentPolicy} (F-05): finds out whether the device is enrolled and who
 * started the activity, and logs a refused attempt. Called from BaseActivity before the extras are applied.
 */
public final class EnrollmentIntentGuard {

    private EnrollmentIntentGuard() {
    }

    /** True when the extras of the activity's intent may be applied to the enrollment. */
    public static boolean allow(Activity activity) {
        Intent intent = activity.getIntent();
        Bundle extras = intent == null ? null : intent.getExtras();
        boolean hasExtras = false;
        if (extras != null) {
            for (String key : extras.keySet()) {
                if (EnrollmentIntentPolicy.isEnrollmentExtra(key)) {
                    hasExtras = true;
                    break;
                }
            }
        }
        if (!hasExtras) {
            return true;
        }
        Context app = activity.getApplicationContext();
        String deviceId = SettingsHelper.getInstance(app).getDeviceId();
        boolean enrolled = deviceId != null && !deviceId.trim().isEmpty();
        int callerUid = launchedFromUid(activity);
        EnrollmentIntentPolicy.Decision decision =
                EnrollmentIntentPolicy.decide(true, enrolled, callerUid, Process.myUid());
        if (!decision.apply) {
            String pkg = activity.getCallingPackage();
            if (pkg == null && activity.getReferrer() != null) {
                pkg = activity.getReferrer().getHost();
            }
            RemoteLogger.log(app, Const.LOG_WARN, EnrollmentIntentPolicy.formatRefusal(callerUid, pkg));
        }
        return decision.apply;
    }

    /**
     * True when the activity was started by the shell, root or the launcher itself: the provisioning path. Other
     * device-setup extras (screen rotation lock) are applied only then.
     */
    public static boolean trustedCaller(Activity activity) {
        return EnrollmentIntentPolicy.isTrustedCaller(launchedFromUid(activity), Process.myUid());
    }

    /** Activity.getLaunchedFromUid() is hidden but present on every Android release this launcher runs on. */
    private static int launchedFromUid(Activity activity) {
        try {
            return (Integer) Activity.class.getMethod("getLaunchedFromUid").invoke(activity);
        } catch (Throwable t) {
            return EnrollmentIntentPolicy.UID_UNKNOWN;
        }
    }
}
