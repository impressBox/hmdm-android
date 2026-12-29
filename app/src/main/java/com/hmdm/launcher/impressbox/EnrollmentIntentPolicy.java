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

/**
 * F-05: who may change the enrollment (server URL, device ID, configuration) through the extras of the
 * intent that starts the launcher (com.hmdm.BASE_URL, DEVICE_ID, CONFIG, ...). The HOME activity is exported,
 * so any app on the panel can send such an intent. Pure Java, covered by JVM unit tests.
 *
 * Rule: a device that is not enrolled yet takes the extras (first provisioning). An enrolled device ignores
 * them, unless the intent was started by the shell (adb, uid 2000) or root: that is how the Writer
 * re-provisions a panel (am start -S with DEVICE_ID / CONFIG), and whoever has adb shell owns the panel anyway.
 * A caller that cannot be identified counts as untrusted. The launcher's own uid is NOT trusted: an intent that the
 * launcher starts on behalf of a local caller would otherwise pass as a trusted start. The launcher never starts its
 * own activity with enrolment extras; the Writer's provisioning uses am start as shell.
 */
public final class EnrollmentIntentPolicy {

    public static final int UID_UNKNOWN = -1;
    public static final int UID_ROOT = 0;
    public static final int UID_SHELL = 2000;

    /** Prefix of the log line about a refused attempt; keep it stable (P1.2/P1.3 turn it into an event). */
    public static final String LOG_PREFIX = "enroll_intent";

    public enum Decision {
        /** The intent carries no enrollment extras: nothing to decide. */
        NO_EXTRAS(true),
        /** Not enrolled yet: first provisioning. */
        ACCEPT_NOT_ENROLLED(true),
        /** Enrolled, but started by adb shell, root . */
        ACCEPT_TRUSTED_CALLER(true),
        /** Enrolled and started by someone else (or by an unknown caller): the extras are dropped. */
        REFUSE_ENROLLED(false);

        public final boolean apply;

        Decision(boolean apply) {
            this.apply = apply;
        }
    }

    private EnrollmentIntentPolicy() {
    }

    public static Decision decide(boolean hasEnrollmentExtras, boolean enrolled, int callerUid) {
        if (!hasEnrollmentExtras) {
            return Decision.NO_EXTRAS;
        }
        if (!enrolled) {
            return Decision.ACCEPT_NOT_ENROLLED;
        }
        if (isTrustedCaller(callerUid)) {
            return Decision.ACCEPT_TRUSTED_CALLER;
        }
        return Decision.REFUSE_ENROLLED;
    }

    public static boolean isTrustedCaller(int callerUid) {
        if (callerUid == UID_UNKNOWN) {
            return false;
        }
        return callerUid == UID_SHELL || callerUid == UID_ROOT;
    }

    /** True for the intent extras that change the enrollment. */
    public static boolean isEnrollmentExtra(String key) {
        return "com.hmdm.BASE_URL".equals(key) || "com.hmdm.SECONDARY_BASE_URL".equals(key)
                || "com.hmdm.SERVER_PROJECT".equals(key) || "com.hmdm.DEVICE_ID".equals(key)
                || "com.hmdm.CONFIG".equals(key) || "com.hmdm.GROUP".equals(key)
                || "com.hmdm.CUSTOMER".equals(key) || "com.hmdm.CERTS".equals(key)
                || "com.hmdm.DEVICE_ID_USE".equals(key) || "ru.headwind.kiosk.DEVICE_ID".equals(key);
    }

    /** One log line for a refused attempt. Never contains the extra values (they may be crafted). */
    public static String formatRefusal(int callerUid, String callerPackage) {
        return LOG_PREFIX + " refused uid=" + callerUid
                + (callerPackage != null ? " package=" + callerPackage : "")
                + " reason=enrolled";
    }
}
