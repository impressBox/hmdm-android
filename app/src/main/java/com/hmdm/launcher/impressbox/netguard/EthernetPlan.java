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

package com.hmdm.launcher.impressbox.netguard;

import com.fasterxml.jackson.databind.JsonNode;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandResult;
import com.hmdm.launcher.impressbox.shell.AdbShell;

/**
 * Everything {@code ethernetSet} decides before the guard starts (pure): is the class proven, is the input sane, is the
 * route there and does the device have the privilege it needs. A refusal means nothing was written and the guard did not
 * start. Order: class, input, route, privilege.
 */
public final class EthernetPlan {

    /** Either a refusal (change null) or the change to hand to the guard. */
    public static final class Prepared {
        public final CommandResult refusal;
        public final NetworkGuard.Change change;
        public final int verifySeconds;

        Prepared(CommandResult refusal, NetworkGuard.Change change, int verifySeconds) {
            this.refusal = refusal;
            this.change = change;
            this.verifySeconds = verifySeconds;
        }
    }

    private EthernetPlan() {
    }

    /**
     * Whether the shell route can work at this level: root on any Android; the shell UID only on Android 8-10, where the
     * service asks for CONNECTIVITY_INTERNAL, which the shell package holds. From Android 11 it asks for NETWORK_STACK
     * (docs/ethernet-static-ip.md 3.1). Null when it can, else why not.
     */
    public static String shellRouteProblem(int sdk, AdbShell.Level level) {
        return shellRouteProblem(sdk, level, true);
    }

    /**
     * As above, and the shell route is offered only with {@code adb_mode=keep}: the restore after a reboot or crash needs
     * the local adbd, which the other modes close at boot.
     */
    public static String shellRouteProblem(int sdk, AdbShell.Level level, boolean adbModeKeep) {
        if (!adbModeKeep) {
            return "the Ethernet shell route needs adb_mode=keep: a restore after a reboot needs the local adbd";
        }
        if (level == null || level == AdbShell.Level.NONE) {
            return "the local adb shell is not reachable";
        }
        if (level == AdbShell.Level.SHELL && sdk > 29) {
            return "the shell UID may set Ethernet only on Android 8-10; this device needs root";
        }
        return null;
    }

    public static Prepared prepare(JsonNode args, EthernetClasses.Entry cls, int sdk, AdbShell.Level level,
                                   EthernetRoutes routes) {
        return prepare(args, cls, sdk, level, routes, true, null, null);
    }

    public static Prepared prepare(JsonNode args, EthernetClasses.Entry cls, int sdk, AdbShell.Level level,
                                   EthernetRoutes routes, boolean adbModeKeep, EthernetLinkWait.Probe link,
                                   EthernetLinkWait.Clock clock) {
        if (cls == null) {
            return refuse(CommandCode.UNSUPPORTED, "ethernetSet is not proven on this device class");
        }
        EthernetConfig target = EthernetRules.fromArgs(args);
        String iface = args.path("iface").asText(EthernetRules.DEFAULT_IFACE);
        if (target == null) {
            return refuse(CommandCode.BAD_ARGUMENT, "mode is neither dhcp nor static");
        }
        if (!EthernetRules.ifaceOk(iface)) {
            return refuse(CommandCode.BAD_ARGUMENT, "iface is not an interface name");
        }
        String bad = EthernetRules.check(target);
        if (bad != null) {
            return refuse(CommandCode.BAD_ARGUMENT, bad);
        }
        EthernetRoute route = routes.find(cls.routeId);
        if (route == null) {
            return refuse(CommandCode.UNSUPPORTED, "route " + cls.routeId + " is not present on this device");
        }
        if (EthernetShellRoute.ID.equals(cls.routeId)) {
            String why = shellRouteProblem(sdk, level, adbModeKeep);
            if (why != null) {
                return refuse(CommandCode.NEEDS_PRIVILEGE, why);
            }
        }
        return new Prepared(null, new EthernetChange(route, iface, target, link, clock), args.path("verifySeconds").asInt(0));
    }

    private static Prepared refuse(CommandCode code, String why) {
        return new Prepared(CommandResult.of(code, why), null, 0);
    }
}
