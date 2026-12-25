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
package com.hmdm.launcher.impressbox.shell;

import com.hmdm.launcher.impressbox.adb.OnOffSetting;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandPolicy;
import com.hmdm.launcher.impressbox.command.CommandResult;

import java.util.ArrayList;
import java.util.List;

/** Small decisions around {@code exec}, kept apart from Android so they can be tested. Pure Java. */
public final class ShellRules {

    /** HMDM configuration setting that gates {@code exec} and {@code adbSession}. Default off. */
    public static final String SETTING_REMOTE_SHELL = OnOffSetting.REMOTE_SHELL;
    public static final int DEFAULT_PORT = 5555;
    public static final int DEFAULT_TIMEOUT_SECONDS = 30;
    public static final int DEFAULT_MAX_OUTPUT = 65536;
    /** How much of the output goes into the result itself (the rest is in the diag chunks). */
    public static final int INLINE_CHARS = 2000;

    private ShellRules() {
    }

    /** True for on, true, 1 (any case); absent, empty or anything else is off. The same reading as adbSession's (P3.4). */
    public static boolean remoteShellOn(String value) {
        return OnOffSetting.isOn(value);
    }

    /**
     * The refusal of the {@code remote_shell} gate for this command, null when the command may go on. Asked before the
     * privilege check: without the setting the answer is MANAGED_BY_CONFIG, not NEEDS_PRIVILEGE.
     */
    public static CommandResult gate(String cmd, String remoteShellSetting) {
        if ("exec".equals(cmd) && !remoteShellOn(remoteShellSetting)) {
            return CommandResult.of(CommandCode.MANAGED_BY_CONFIG,
                    "exec is switched off: the configuration has not set " + SETTING_REMOTE_SHELL + " to on");
        }
        return null;
    }

    /**
     * The ports to try for the local adbd: the one of {@code service.adb.tcp.port} first when it is set and valid,
     * then 5555.
     */
    public static List<Integer> ports(String adbTcpPortProperty) {
        List<Integer> list = new ArrayList<>();
        if (adbTcpPortProperty != null) {
            String t = adbTcpPortProperty.trim();
            if (!t.isEmpty() && t.length() <= 5 && t.chars().allMatch(Character::isDigit)) {
                int p = Integer.parseInt(t);
                if (p > 0 && p < 65536 && p != DEFAULT_PORT) {
                    list.add(p);
                }
            }
        }
        list.add(DEFAULT_PORT);
        return list;
    }

    /** The name of the level for status and capabilities: root, shell, or null when the local ADB gives nothing. */
    public static String levelName(AdbShell.Level level) {
        switch (level) {
            case ROOT:
                return "root";
            case SHELL:
                return "shell";
            default:
                return null;
        }
    }

    /**
     * The code name under which a command is listed as not available in getCapabilities, null when it is available.
     * Same order as the executor: handler, Android version, configuration gate, privilege.
     */
    public static String unavailableReason(CommandPolicy.Entry e, boolean hasHandler, int sdk, boolean deviceOwner,
                                           AdbShell.Level shell, boolean readLogsAndDump, String remoteShellSetting) {
        if (!hasHandler || sdk < e.minSdk) {
            return CommandCode.UNSUPPORTED.name();
        }
        if (gate(e.name, remoteShellSetting) != null) {
            return CommandCode.MANAGED_BY_CONFIG.name();
        }
        switch (e.level) {
            case L0:
                return deviceOwner ? null : CommandCode.NOT_DEVICE_OWNER.name();
            case L1:
                return readLogsAndDump || shell != AdbShell.Level.NONE ? null : CommandCode.NEEDS_PRIVILEGE.name();
            case L2:
                return shell != AdbShell.Level.NONE ? null : CommandCode.NEEDS_PRIVILEGE.name();
            case L3:
                return shell == AdbShell.Level.ROOT ? null : CommandCode.NEEDS_PRIVILEGE.name();
            default:
                return null;
        }
    }

    /**
     * For code that uses the local ADB by itself, not for a command: runs {@code check} only when the launcher setting
     * {@code local_shell_auto} is on, else null without touching the shell.
     */
    public static <T> T byItself(String localShellAutoSetting, java.util.function.Supplier<T> check) {
        return OnOffSetting.isOn(localShellAutoSetting) ? check.get() : null;
    }

    /** True for a package name that is safe to put into {@code am force-stop} and {@code pm grant}. */
    public static boolean safePackage(String pkg) {
        return pkg != null && pkg.matches("[A-Za-z][A-Za-z0-9_.]{0,199}");
    }

    /** The first {@code max} characters, cut at a line end when one is near, for the inline part of a result. */
    public static String head(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int cut = text.lastIndexOf('\n', max);
        if (cut < max / 2) {
            cut = max;
        }
        // do not cut a surrogate pair
        if (cut > 0 && Character.isHighSurrogate(text.charAt(cut - 1))) {
            cut--;
        }
        return text.substring(0, cut);
    }
}
