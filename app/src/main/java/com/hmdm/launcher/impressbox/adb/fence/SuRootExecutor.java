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

/**
 * Route {@code su}: the fixed script runs as {@code su -c '<script>'} through a {@link ShellRunner}. Used only when
 * the configuration says {@code adb_root_route=su}. The script is built by {@link FenceRules} from validated values;
 * it is quoted here so it travels as one argument.
 */
public final class SuRootExecutor implements RootExecutor {

    private final ShellRunner runner;

    public SuRootExecutor(ShellRunner runner) {
        this.runner = runner;
    }

    @Override
    public String route() {
        return RootRoute.SU.wire;
    }

    @Override
    public RootOutcome run(String script, long timeoutMs) {
        ShellRunner.Result r;
        try {
            r = runner.run(commandLine(script), timeoutMs);
        } catch (RuntimeException e) {
            return RootOutcome.soft("root_error");
        }
        return classify(r);
    }

    /** The tool could not initialise the IPv6 filter table at all (the table is not in the kernel). Any other IPv6 failure is not this. */
    static boolean v6TableMissing(String lowerOutput) {
        return lowerOutput.contains("can't initialize ip6tables table")
                || lowerOutput.contains("cannot initialize ip6tables table");
    }

    static String commandLine(String script) {
        return "su -c '" + script.replace("'", "'\\''") + "'";
    }

    static RootOutcome classify(ShellRunner.Result r) {
        if (r.timedOut) {
            return RootOutcome.soft("root_timeout");
        }
        if (r.exit == 0) {
            return RootOutcome.ok();
        }
        String o = r.output.toLowerCase(java.util.Locale.ROOT);
        if (o.contains("xtables lock") || o.contains("resource temporarily unavailable")
                || o.contains("another app is currently holding")) {
            return RootOutcome.soft("lock_busy");
        }
        if (o.contains(FenceRules.V4_DONE)) {
            if (v6TableMissing(o)) {
                // the kernel has no IPv6 filter table: nothing to load there, the IPv4 half is the fence
                return RootOutcome.okV6Unavailable();
            }
            // the IPv4 half is in place; the script stopped in the IPv6 half
            return RootOutcome.hard("v6_failed");
        }
        if (o.contains(FenceRules.REMOVE_INCOMPLETE)) {
            return RootOutcome.soft("remove_failed");
        }
        if (o.contains("local adb: unreachable")) {
            // the launcher's own ADB client found no adbd: ADB is closed right now (an adbSession opens it)
            return RootOutcome.soft("adbd_away");
        }
        if (o.contains("no chain/target/match") || o.contains("couldn't load match")
                || o.contains("couldn't load target") || o.contains("unknown option")) {
            return RootOutcome.hard("no_match");
        }
        if (o.contains("iptables-restore: not found") || o.contains("iptables: not found")
                || o.contains("ip6tables-restore: not found") || o.contains("iptables-restore: inaccessible")) {
            return RootOutcome.hard("no_iptables");
        }
        if (r.exit == 126 || r.exit == 127 || o.contains("su: not found") || o.contains("su: inaccessible")) {
            return RootOutcome.hard("no_su");
        }
        if (o.contains("permission denied") || o.contains("not allowed")) {
            return RootOutcome.hard("su_denied");
        }
        return RootOutcome.soft("root_command_failed");
    }
}
