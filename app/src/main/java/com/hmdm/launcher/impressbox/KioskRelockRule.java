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
 * When opening an app from the launcher's desktop resumes kiosk mode (pure Java, JVM-tested; KioskRelock is the
 * glue): while kiosk mode is suspended, a person opening the kiosk app (the configuration's main app) from the
 * desktop locks it again instead of just opening it. Only that click counts: the kiosk app coming to front by
 * itself (an update, restart_app, active_source, startPlayer) never relocks while someone may still be working.
 */
final class KioskRelockRule {

    /** Launcher app setting: "false" / "off" / "0" / "no" turns the relock off; default on. */
    static final String APP_SETTING = "kiosk_relock_on_open";

    private KioskRelockRule() {}

    static boolean isEnabled(String setting) {
        if (setting == null) {
            return true;
        }
        String s = setting.trim().toLowerCase(java.util.Locale.ROOT);
        return !(s.equals("false") || s.equals("off") || s.equals("0") || s.equals("no"));
    }

    /**
     * True when opening pkg from the desktop should resume kiosk mode (which then opens the kiosk app itself)
     * instead of opening it as usual.
     */
    static boolean relocksOnLaunch(boolean suspended, boolean enabled, String pkg, String kioskApp,
                                   String launcherApp) {
        if (!suspended || !enabled || pkg == null || kioskApp == null) {
            return false;
        }
        String main = kioskApp.trim();
        // With the launcher itself as the kiosk app there is nothing on the desktop to reopen
        return !main.isEmpty() && main.equals(pkg) && !main.equals(launcherApp);
    }
}
