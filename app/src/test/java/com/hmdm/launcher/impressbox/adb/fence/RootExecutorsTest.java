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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RootExecutorsTest {

    private static final class Fake implements ShellRunner {
        final Result result;
        String last;
        int calls;

        Fake(Result r) {
            this.result = r;
        }

        @Override
        public Result run(String commandLine, long timeoutMs) {
            calls++;
            last = commandLine;
            return result;
        }
    }

    private static RootOutcome su(int exit, String out, boolean timedOut) {
        return new SuRootExecutor(new Fake(new ShellRunner.Result(exit, out, timedOut))).run("true", 1000);
    }

    @Test
    public void scriptTravelsAsOneQuotedArgument() {
        Fake f = new Fake(new ShellRunner.Result(0, "", false));
        new SuRootExecutor(f).run("a <<'X'\nb\nX\n", 5000);
        assertEquals("su -c 'a <<'\\''X'\\''\nb\nX\n'", f.last);
        assertEquals(1, f.calls);
    }

    @Test
    public void exitZeroIsOk() {
        assertEquals(RootOutcome.Kind.OK, su(0, "", false).kind);
        assertNull(su(0, "", false).reason);
    }

    @Test
    public void outcomesAreClassified() {
        assertEquals("root_timeout", su(-1, "", true).reason);
        assertEquals(RootOutcome.Kind.SOFT, su(-1, "", true).kind);
        assertEquals("lock_busy", su(4, "Another app is currently holding the xtables lock", false).reason);
        assertEquals(RootOutcome.Kind.SOFT, su(4, "Resource temporarily unavailable", false).kind);
        assertEquals("no_match", su(2, "iptables v1.8: Couldn't load match `owner':No such file", false).reason);
        assertEquals(RootOutcome.Kind.HARD, su(1, "iptables: No chain/target/match by that name.", false).kind);
        assertEquals("no_iptables", su(127, "sh: iptables-restore: not found", false).reason);
        assertEquals("no_su", su(127, "su: not found", false).reason);
        assertEquals("no_su", su(126, "", false).reason);
        assertEquals("su_denied", su(1, "su: Permission denied", false).reason);
        assertEquals("root_command_failed", su(1, "something else", false).reason);
        assertEquals(RootOutcome.Kind.SOFT, su(1, "something else", false).kind);
    }

    @Test
    public void aThrowingRunnerIsASoftFailure() {
        RootOutcome o = new SuRootExecutor(new ShellRunner() {
            @Override
            public Result run(String commandLine, long timeoutMs) {
                throw new IllegalStateException("x");
            }
        }).run("true", 1000);
        assertEquals(RootOutcome.Kind.SOFT, o.kind);
    }

    @Test
    public void adbdRootReportsUnsupportedAndTouchesNothing() {
        Fake f = new Fake(new ShellRunner.Result(0, "", false));
        RootExecutor e = RootRoutes.forRoute(RootRoute.ADBD_ROOT, f);
        RootOutcome o = e.run("true", 1000);
        assertEquals(RootOutcome.Kind.HARD, o.kind);
        assertEquals("unsupported_route", o.reason);
        assertEquals("adbd_root", e.route());
        assertEquals(0, f.calls);
    }

    @Test
    public void noneHasNoWayToRoot() {
        Fake f = new Fake(new ShellRunner.Result(0, "", false));
        RootExecutor e = RootRoutes.forRoute(RootRoute.NONE, f);
        assertEquals("no_root_route", e.run("true", 1000).reason);
        assertEquals("none", e.route());
        assertEquals(0, f.calls);
    }

    @Test
    public void suRouteIsPickedOnlyForSu() {
        Fake f = new Fake(new ShellRunner.Result(0, "", false));
        assertTrue(RootRoutes.forRoute(RootRoute.SU, f) instanceof SuRootExecutor);
        assertEquals("su", RootRoutes.forRoute(RootRoute.SU, f).route());
    }

    @Test
    public void ipv6FailureAfterTheV4MarkerIsHardV6Failed() {
        RootOutcome o = su(1, "ibx_v4_done\nip6tables-restore v1.8: line 3 failed", false);
        assertEquals(RootOutcome.Kind.HARD, o.kind);
        assertEquals("v6_failed", o.reason);
        // without the marker the same text is the ordinary classification
        assertEquals("root_command_failed", su(1, "can't initialize ip6tables table", false).reason);
        // a good run that printed the marker is simply good
        assertEquals(RootOutcome.Kind.OK, su(0, "ibx_v4_done\n", false).kind);
        // a busy lock after the marker is still a retry, not a hard failure
        assertEquals("lock_busy", su(4, "ibx_v4_done\nAnother app is currently holding the xtables lock", false).reason);
    }

    @Test
    public void aMissingIpv6FilterTableAfterTheV4MarkerIsV6UnavailableNotAFailure() {
        RootOutcome o = su(1, "ibx_v4_done\nip6tables-restore v1.8.7 (legacy): can't initialize ip6tables table `filter': "
                + "Table does not exist (do you need to insmod?)\nPerhaps ip6tables or your kernel needs to be upgraded.", false);
        assertEquals(RootOutcome.Kind.OK, o.kind);
        assertTrue(o.isV6Unavailable());
        assertEquals("v6_unavailable", o.reason);
        // a plain success is not "unavailable"
        assertFalse(su(0, "ibx_v4_done\n", false).isV6Unavailable());
    }

    @Test
    public void everyOtherIpv6FailureStaysHardV6Failed() {
        assertEquals("v6_failed", su(1, "ibx_v4_done\nip6tables-restore: not found", false).reason);
        assertEquals("v6_failed", su(1, "ibx_v4_done\nip6tables-restore: line 4 failed", false).reason);
        assertEquals("v6_failed", su(1, "ibx_v4_done\nip6tables v1.8: Couldn't load match `owner'", false).reason);
        // the same table error WITHOUT the v4 marker: the v4 half is not known to be in place, so no special case
        assertEquals("root_command_failed", su(1, "can't initialize ip6tables table `filter': Table does not exist", false).reason);
    }

    @Test
    public void aRemoveThatLeftSomethingBehindIsASoftFailure() {
        RootOutcome o = su(1, "ibx_remove_incomplete\n", false);
        assertEquals(RootOutcome.Kind.SOFT, o.kind);
        assertEquals("remove_failed", o.reason);
    }

    @Test
    public void noLocalAdbdIsSoftAdbdAway() {
        RootOutcome o = su(255, "local adb: UNREACHABLE", false);
        assertEquals(RootOutcome.Kind.SOFT, o.kind);
        assertEquals("adbd_away", o.reason);
        assertEquals("root_command_failed", su(255, "local adb: UNAUTHORIZED", false).reason);
    }
}
