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
package com.hmdm.launcher.impressbox.events;

import static com.hmdm.launcher.impressbox.events.EventSpec.map;
import static com.hmdm.launcher.impressbox.events.EventSpec.put;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Builders of the boot, configuration, application and push events of docs/launcher-events.json. Pure Java: they
 * only decide the type, the message line and the payload keys (in contract order, unknown values left out). The
 * secrets rule is kept by what they accept: names of settings, never values; a push's type and size, never its
 * payload; a command id, never the envelope.
 */
public final class StructuredEvents {

    public static final int MAX_CHANGED_KEYS = 50;
    public static final int MAX_REASON_CHARS = 300;

    private static final Pattern SAFE_TOKEN = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    private StructuredEvents() {
    }

    // ---- boot --------------------------------------------------------------------------------------------------

    /**
     * launcher.boot. bootCount null when the ROM has no Settings.Global.BOOT_COUNT; bootReason null when it is not
     * readable without root; previousVersion only on the first boot event after a launcher update; bootEpochMs is
     * the wall clock minus uptime (null when the clock was not set yet); lastSeenTs is the last time the launcher
     * was seen running before this boot (the closest thing to "previous stop"; null when unknown).
     */
    public static EventSpec boot(Long bootCount, String bootReason, long uptimeMs, long versionCode,
                                 String versionName, String previousVersion, String androidRelease, int sdk,
                                 String manufacturer, String model, boolean deviceOwner, Long bootEpochMs,
                                 Long lastSeenTs) {
        Map<String, Object> p = map();
        put(p, "bootCount", bootCount);
        put(p, "bootReason", blankToNull(bootReason));
        p.put("uptimeMs", uptimeMs);
        p.put("versionCode", versionCode);
        put(p, "previousVersion", blankToNull(previousVersion));
        put(p, "androidRelease", androidRelease);
        p.put("sdk", sdk);
        put(p, "manufacturer", manufacturer);
        put(p, "model", model);
        p.put("deviceOwner", deviceOwner);
        put(p, "bootEpochMs", bootEpochMs);
        put(p, "lastSeenTs", lastSeenTs);
        StringBuilder m = new StringBuilder("Boot");
        if (bootCount != null) {
            m.append(' ').append(bootCount);
        }
        if (blankToNull(bootReason) != null) {
            m.append(", reason ").append(bootReason);
        }
        m.append(", launcher ").append(versionName == null ? "?" : versionName);
        if (blankToNull(previousVersion) != null) {
            m.append(" (was ").append(previousVersion).append(')');
        }
        return new EventSpec("launcher.boot", EventDocuments.SEVERITY_INFO, m.toString(), p);
    }

    // ---- safe mode ---------------------------------------------------------------------------------------------

    /**
     * launcher.safemode.state. state: safe, bare, retry or recovered; crashes: early crashes counted with all
     * modules on; retryInSec only for safe and bare.
     */
    public static EventSpec safeMode(String state, int crashes, int failedRetries, Long retryInSec, long versionCode) {
        Map<String, Object> p = map();
        p.put("state", state);
        p.put("crashes", crashes);
        p.put("failedRetries", failedRetries);
        put(p, "retryInSec", retryInSec);
        p.put("versionCode", versionCode);
        String m = "Safe mode: " + state + ", " + crashes + " early crashes"
                + (retryInSec == null ? "" : ", retry in " + retryInSec + " s");
        return new EventSpec("launcher.safemode.state",
                "recovered".equals(state) ? EventDocuments.SEVERITY_INFO : EventDocuments.SEVERITY_WARN, m, p);
    }

    // ---- configuration -----------------------------------------------------------------------------------------

    /**
     * launcher.config.updated. changedKeys are names of top-level settings (null when there was nothing to compare
     * with, e.g. the first sync); configName and the application counts are left out when null; revision is a short
     * fingerprint of the whole configuration (not reversible, no values).
     */
    public static EventSpec configUpdated(String trigger, boolean changed, String configName,
                                          List<String> changedKeys, Integer appsToInstall, Integer appsToRemove,
                                          long durationMs, String revision) {
        List<String> keys = changedKeys == null ? null : new ArrayList<>(changedKeys);
        int total = keys == null ? 0 : keys.size();
        if (keys != null && keys.size() > MAX_CHANGED_KEYS) {
            keys = new ArrayList<>(keys.subList(0, MAX_CHANGED_KEYS));
        }
        Map<String, Object> p = map();
        p.put("trigger", trigger);
        p.put("changed", changed);
        put(p, "configName", blankToNull(configName));
        if (keys != null && !keys.isEmpty()) {
            p.put("changedKeys", keys);
        }
        put(p, "appsToInstall", appsToInstall);
        put(p, "appsToRemove", appsToRemove);
        p.put("durationMs", durationMs);
        put(p, "configRevision", blankToNull(revision));
        StringBuilder m = new StringBuilder("Configuration updated (").append(trigger).append(')');
        List<String> parts = new ArrayList<>();
        if (!changed) {
            parts.add("no change");
        } else if (total > 0) {
            parts.add(total + (total == 1 ? " setting changed" : " settings changed"));
        } else {
            parts.add("changed");
        }
        if (appsToInstall != null && appsToInstall > 0) {
            parts.add(appsToInstall + (appsToInstall == 1 ? " app to install" : " apps to install"));
        }
        if (appsToRemove != null && appsToRemove > 0) {
            parts.add(appsToRemove + (appsToRemove == 1 ? " app to remove" : " apps to remove"));
        }
        m.append(": ").append(join(parts));
        return new EventSpec("launcher.config.updated", EventDocuments.SEVERITY_INFO, m.toString(), p);
    }

    /** launcher.config.failed. stage is connect, http, parse or apply. */
    public static EventSpec configFailed(String trigger, String stage, Integer httpStatus, String reason,
                                         int failuresInRow) {
        String r = cutReason(reason);
        Map<String, Object> p = map();
        p.put("trigger", trigger);
        p.put("stage", stage);
        put(p, "httpStatus", httpStatus);
        put(p, "reason", r);
        p.put("failuresInRow", failuresInRow);
        String m = "Configuration sync failed (" + trigger + "): " + stage + (r == null ? "" : ", " + r) + "; "
                + failuresInRow + " in a row";
        return new EventSpec("launcher.config.failed", EventDocuments.SEVERITY_WARN, m, p);
    }

    // ---- applications ------------------------------------------------------------------------------------------

    /** launcher.app.installed: the package was not on the device before. */
    public static EventSpec appInstalled(String pkg, String version, Long versionCode, String trigger, String cmdId,
                                         Long durationMs) {
        Map<String, Object> p = appBase(pkg, version, versionCode);
        put(p, "trigger", trigger);
        put(p, "cmdId", cmdId);
        put(p, "durationMs", durationMs);
        return new EventSpec("launcher.app.installed", EventDocuments.SEVERITY_INFO,
                "Installed " + pkg + (version == null ? "" : " " + version), p);
    }

    /** launcher.app.updated: another version replaced the installed one. */
    public static EventSpec appUpdated(String pkg, String version, Long versionCode, String previousVersion,
                                       String trigger, String cmdId, Long durationMs) {
        Map<String, Object> p = appBase(pkg, version, versionCode);
        put(p, "previousVersion", previousVersion);
        put(p, "trigger", trigger);
        put(p, "cmdId", cmdId);
        put(p, "durationMs", durationMs);
        String m = "Updated " + pkg + (previousVersion == null ? "" : " " + previousVersion + " ->")
                + (version == null ? "" : " " + version);
        return new EventSpec("launcher.app.updated", EventDocuments.SEVERITY_INFO, m, p);
    }

    /** launcher.app.removed: version is the one that was removed. */
    public static EventSpec appRemoved(String pkg, String version, Long versionCode, String trigger, String cmdId) {
        Map<String, Object> p = appBase(pkg, version, versionCode);
        put(p, "trigger", trigger);
        put(p, "cmdId", cmdId);
        return new EventSpec("launcher.app.removed", EventDocuments.SEVERITY_INFO,
                "Removed " + pkg + (version == null ? "" : " " + version), p);
    }

    /**
     * launcher.app.failed: one per failed attempt. operation install, update or remove; stage download, verify,
     * install or uninstall.
     */
    public static EventSpec appFailed(String pkg, String operation, String stage, String targetVersion,
                                      String installedVersion, String reason, Integer httpStatus, int attempt,
                                      String trigger, String cmdId) {
        String r = cutReason(reason);
        Map<String, Object> p = map();
        p.put("pkg", pkg);
        p.put("operation", operation);
        p.put("stage", stage);
        put(p, "targetVersion", targetVersion);
        put(p, "installedVersion", installedVersion);
        put(p, "reason", r);
        put(p, "httpStatus", httpStatus);
        p.put("attempt", attempt);
        put(p, "trigger", trigger);
        put(p, "cmdId", cmdId);
        String what = "remove".equals(operation) ? "Removal of " + pkg
                : ("update".equals(operation) ? "Update of " : "Install of ") + pkg
                + (targetVersion == null ? "" : " to " + targetVersion);
        String m = what + " failed at " + stage + (r == null ? "" : ": " + r) + " (attempt " + attempt + ")";
        return new EventSpec("launcher.app.failed", EventDocuments.SEVERITY_ERROR, m, p);
    }

    private static Map<String, Object> appBase(String pkg, String version, Long versionCode) {
        Map<String, Object> p = map();
        p.put("pkg", pkg);
        put(p, "version", version);
        put(p, "versionCode", versionCode);
        return p;
    }

    // ---- push --------------------------------------------------------------------------------------------------

    /**
     * launcher.push.received: the type (cut to a safe token, anything else becomes "other"), the payload size and
     * whether this build handles the type. cmdId only for impressbox.cmd, and only the command id.
     */
    public static EventSpec pushReceived(String messageType, int payloadBytes, String transport, boolean handled,
                                         String cmdId) {
        String type = messageType != null && SAFE_TOKEN.matcher(messageType).matches() ? messageType : "other";
        Map<String, Object> p = map();
        p.put("messageType", type);
        p.put("payloadBytes", payloadBytes);
        put(p, "transport", transport);
        p.put("handled", handled);
        put(p, "cmdId", cmdId);
        return new EventSpec("launcher.push.received", EventDocuments.SEVERITY_INFO, "Push received: " + type, p);
    }

    // ---- helpers -----------------------------------------------------------------------------------------------

    /** A reason of at most 300 characters on one line; null when empty. */
    public static String cutReason(String reason) {
        if (reason == null) {
            return null;
        }
        String r = reason.replace('\n', ' ').replace('\r', ' ').trim();
        if (r.isEmpty()) {
            return null;
        }
        if (r.length() <= MAX_REASON_CHARS) {
            return r;
        }
        int end = MAX_REASON_CHARS - 1;
        if (Character.isHighSurrogate(r.charAt(end - 1))) {
            end--;
        }
        return r.substring(0, end) + "…";
    }

    private static String blankToNull(String s) {
        return s == null || s.trim().isEmpty() ? null : s;
    }

    private static String join(List<String> parts) {
        StringBuilder b = new StringBuilder();
        for (String s : parts) {
            if (b.length() > 0) {
                b.append(", ");
            }
            b.append(s);
        }
        return b.toString();
    }
}
