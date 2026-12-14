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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.launcher.impressbox.command.BootSnapshot;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandResult;
import com.hmdm.launcher.impressbox.netguard.NetworkGuard.Outcome;
import com.hmdm.launcher.impressbox.netguard.NetworkGuard.Verdict;
import com.hmdm.launcher.impressbox.shell.AdbShell;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** ethernetSet through the real NetworkGuard with a fake route and device: every path of P4.3d1. */
public class EthernetGuardTest {

    private static final long T0 = 1_800_000_000_000L;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private File file;
    private FakeRoute route;
    private EthernetRoutes routes;
    private Dev dev;
    private Rec events;
    private GuardStore store;
    private NetworkGuard guard;

    private static EthernetConfig oldStatic() {
        return EthernetConfig.staticIp("10.0.0.50", 24, "10.0.0.1", Arrays.asList("10.0.0.2"));
    }

    private static EthernetConfig wanted() {
        return EthernetConfig.staticIp("192.168.1.20", 24, "192.168.1.1", Arrays.asList("1.1.1.1", "8.8.8.8"));
    }

    private static final class FakeRoute implements EthernetRoute {
        EthernetConfig current = EthernetConfig.dhcp();
        boolean readFails;
        boolean ignoreWrites;
        int writeFailsLeft;
        int writes;
        Runnable onWrite;
        final List<String> log = new ArrayList<>();

        @Override
        public String id() {
            return "fake";
        }

        @Override
        public EthernetConfig read(String iface) throws Exception {
            if (readFails) {
                throw new Exception("binder died");
            }
            return current;
        }

        @Override
        public void write(String iface, EthernetConfig config) throws Exception {
            writes++;
            if (onWrite != null) {
                onWrite.run();
            }
            if (writeFailsLeft > 0) {
                writeFailsLeft--;
                throw new Exception("SecurityException: needs NETWORK_STACK");
            }
            log.add(iface + " " + config.mode());
            if (!ignoreWrites) {
                current = config;
            }
        }
    }

    private class Dev implements NetworkGuard.Device {
        long now = T0;
        long elapsed = 500_000;
        long bootCount = 7;
        int okFromProbe = Integer.MAX_VALUE;
        int probes;
        int restoreFailsLeft;
        int restoreCalls;

        @Override
        public void restore(String kind, String previous) throws Exception {
            restoreCalls++;
            if (restoreFailsLeft > 0) {
                restoreFailsLeft--;
                throw new Exception("local adb shell: closed");
            }
            assertEquals(NetState.ETHERNET, kind);
            EthernetChange.restore(previous, routes);
        }

        @Override
        public boolean hmdmReachable() {
            probes++;
            advance(1_000);
            return probes >= okFromProbe;
        }

        @Override
        public BootSnapshot boot() {
            return new BootSnapshot(bootCount, elapsed, now, null);
        }

        @Override
        public long nowMs() {
            return now;
        }

        @Override
        public long elapsedMs() {
            return elapsed;
        }

        @Override
        public void sleep(long ms) {
            advance(ms);
        }

        void advance(long ms) {
            now += ms;
            elapsed += ms;
        }
    }

    private static final class Rec implements NetworkGuard.Events {
        final List<String> types = new ArrayList<>();
        final List<String> payloads = new ArrayList<>();

        @Override
        public void emit(String type, String severity, String message, Map<String, Object> payload) {
            types.add(type);
            payloads.add(message + " " + payload);
        }
    }

    @Before
    public void setUp() {
        file = new File(tmp.getRoot(), "netguard/pending.json");
        route = new FakeRoute();
        routes = new EthernetRoutes().add(route);
        dev = new Dev();
        events = new Rec();
        store = new GuardStore(file);
        guard = new NetworkGuard(store, dev, events);
    }

    private NetworkGuard freshProcess() {
        return new NetworkGuard(new GuardStore(file), dev, events);
    }

    private EthernetChange change(EthernetConfig target) {
        return new EthernetChange(route, "eth0", target);
    }

    // --- keep ----------------------------------------------------------------------------------------------

    @Test
    public void keepsTheNewConfigurationWhenHmdmAnswers() {
        route.current = oldStatic();
        dev.okFromProbe = 1;
        Outcome o = guard.run("c1", change(wanted()), 90);
        assertEquals(Verdict.KEPT, o.verdict);
        assertTrue(wanted().sameAs(route.current));
        assertEquals(1, route.writes);
        assertFalse(store.exists());
        CommandResult res = NetCommandRules.toResult(o);
        assertEquals(CommandCode.OK, res.code);
        assertEquals("fake", res.data.path("route").asText());
        assertEquals("eth0", res.data.path("iface").asText());
        assertEquals("static", res.data.path("previous").path("mode").asText());
        assertEquals("10.0.0.50", res.data.path("previous").path("address").asText());
    }

    @Test
    public void dhcpIsTheRestoreStateWhenTheDeviceWasOnDhcpAndTheResultSaysSo() {
        dev.okFromProbe = 1;
        Outcome o = guard.run("c1", change(wanted()), 90);
        assertEquals(Verdict.KEPT, o.verdict);
        assertEquals("dhcp", NetCommandRules.toResult(o).data.path("previous").path("mode").asText());
    }

    // --- the record comes first -----------------------------------------------------------------------------

    @Test
    public void currentConfigurationIsOnDiskBeforeAnythingIsWritten() throws Exception {
        route.current = oldStatic();
        final AtomicReference<GuardRecord> seen = new AtomicReference<>();
        route.onWrite = () -> seen.set(store.read());
        dev.okFromProbe = 1;
        guard.run("c1", change(wanted()), 90);
        GuardRecord r = seen.get();
        assertNotNull(r);
        assertEquals(GuardRecord.PREPARED, r.phase);
        assertEquals("ethernetSet", r.kind);
        assertEquals("c1", r.cmdId);
        EthernetConfig inRecord = EthernetConfig.fromJson(new ObjectMapper().readTree(r.previous).path("config"));
        assertTrue(oldStatic().sameAs(inRecord));
        assertFalse(r.previous.contains("192.168.1.20")); // the new value is not in the restore state
    }

    @Test
    public void nothingIsWrittenWhenTheCurrentConfigurationCannotBeRead() {
        route.readFails = true;
        Outcome o = guard.run("c1", change(wanted()), 90);
        assertEquals(Verdict.NOT_STARTED, o.verdict);
        assertEquals(0, route.writes);
        assertFalse(store.exists());
    }

    // --- rollback ------------------------------------------------------------------------------------------

    @Test
    public void rollsBackWhenHmdmIsUnreachable() {
        route.current = oldStatic();
        Outcome o = guard.run("c1", change(wanted()), 60);
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertTrue(oldStatic().sameAs(route.current));
        assertEquals(Arrays.asList("eth0 static", "eth0 static"), route.log);
        assertFalse(store.exists());
        CommandResult res = NetCommandRules.toResult(o);
        assertEquals(CommandCode.ROLLED_BACK, res.code);
        assertEquals("10.0.0.50", res.data.path("previous").path("address").asText());
    }

    @Test
    public void rollsBackToDhcpWhenTheDeviceWasOnDhcp() {
        Outcome o = guard.run("c1", change(wanted()), 30);
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertTrue(route.current.dhcp);
    }

    @Test
    public void aFailedWriteIsFailedAndTheOldConfigurationStays() {
        route.current = oldStatic();
        route.writeFailsLeft = 1; // the apply write fails, the restore write goes through
        Outcome o = guard.run("c1", change(wanted()), 90);
        assertEquals(Verdict.APPLY_FAILED, o.verdict);
        assertEquals(CommandCode.FAILED, o.verdict.code);
        assertTrue(oldStatic().sameAs(route.current));
        assertFalse(store.exists());
        assertTrue(o.detail, o.detail.contains("SecurityException"));
    }

    @Test
    public void aWriteThatDoesNotShowInTheReadBackIsFailed() {
        route.current = oldStatic();
        route.ignoreWrites = true; // the vendor API says Succeeded and changes nothing
        Outcome o = guard.run("c1", change(wanted()), 90);
        assertEquals(Verdict.APPLY_FAILED, o.verdict);
        assertTrue(o.detail, o.detail.contains("read-back"));
        assertTrue(oldStatic().sameAs(route.current));
    }

    // --- restore failures ----------------------------------------------------------------------------------

    @Test
    public void failedRestoreIsRetriedThreeTimesKeptAndFinishedAtNextStart() {
        route.current = oldStatic();
        dev.restoreFailsLeft = 99;
        Outcome o = guard.run("c1", change(wanted()), 30);
        assertEquals(Verdict.ROLLBACK_FAILED, o.verdict);
        assertEquals(NetworkGuard.RESTORE_TRIES, dev.restoreCalls);
        assertTrue(store.exists());
        assertTrue(wanted().sameAs(route.current)); // still the new value: the record stays
        dev.restoreFailsLeft = 0;
        Outcome again = freshProcess().recover();
        assertEquals(Verdict.ROLLED_BACK, again.verdict);
        assertEquals("c1", again.cmdId);
        assertTrue(again.recovered);
        assertTrue(oldStatic().sameAs(route.current));
        assertFalse(store.exists());
    }

    @Test
    public void aRestoreWhoseReadBackDiffersCountsAsFailed() {
        route.current = oldStatic();
        route.writeFailsLeft = 0;
        route.onWrite = () -> {
            if (route.writes > 1) {
                route.ignoreWrites = true; // the restore write is swallowed
            }
        };
        Outcome o = guard.run("c1", change(wanted()), 30);
        assertEquals(Verdict.ROLLBACK_FAILED, o.verdict);
        assertTrue(store.exists());
    }

    @Test
    public void restoreFailsWhenTheRouteIsGoneOrTheStateIsDamaged() {
        // a record of a later start whose route no longer exists (class removed from the list)
        String state = NetState.ethernet("eth0", "vanished", oldStatic());
        try {
            EthernetChange.restore(state, routes);
            org.junit.Assert.fail();
        } catch (Exception e) {
            assertTrue(e.getMessage().contains("vanished"));
        }
        try {
            EthernetChange.restore("not json", routes);
            org.junit.Assert.fail();
        } catch (Exception e) {
            assertTrue(e.getMessage().contains("not usable"));
        }
    }

    // --- reboot or crash in the middle ---------------------------------------------------------------------

    @Test
    public void crashAfterTheWriteRestoresAtNextStartAndAnswersRolledBack() {
        route.current = oldStatic();
        final NetworkGuard.Change inner = change(wanted());
        NetworkGuard.Change dying = new NetworkGuard.Change() {
            @Override
            public String kind() {
                return inner.kind();
            }

            @Override
            public String capture() throws Exception {
                return inner.capture();
            }

            @Override
            public String apply() throws Exception {
                inner.apply();
                throw new Error("process killed");
            }
        };
        try {
            guard.run("c1", dying, 90);
            org.junit.Assert.fail();
        } catch (Error expected) {
            // gone
        }
        assertTrue(wanted().sameAs(route.current));
        assertTrue(store.exists());
        dev.advance(4_000);
        dev.okFromProbe = 1; // HMDM answers, but a change cut off in apply is not trusted
        Outcome o = freshProcess().recover();
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertEquals("c1", o.cmdId);
        assertEquals("ethernetSet", o.kind);
        assertTrue(o.recovered);
        assertTrue(oldStatic().sameAs(route.current));
        assertEquals(CommandCode.ROLLED_BACK, NetCommandRules.toResult(o).code);
        assertTrue(NetCommandRules.toResult(o).data.path("recovered").asBoolean());
    }

    @Test
    public void rebootWhileVerifyingRestoresTheOldConfiguration() {
        route.current = oldStatic();
        // the wait is cut off: a record in phase verifying stays, as when the box rebooted on the wrong address
        dev.okFromProbe = Integer.MAX_VALUE;
        final AtomicReference<Boolean> once = new AtomicReference<>(false);
        NetworkGuard.Change cut = new NetworkGuard.Change() {
            private final NetworkGuard.Change inner = change(wanted());

            @Override
            public String kind() {
                return inner.kind();
            }

            @Override
            public String capture() throws Exception {
                return inner.capture();
            }

            @Override
            public String apply() throws Exception {
                String r = inner.apply();
                once.set(true);
                return r;
            }
        };
        NetworkGuard dyingGuard = new NetworkGuard(store, new Dev() {
            @Override
            public boolean hmdmReachable() {
                throw new Error("power cut");
            }
        }, events);
        try {
            dyingGuard.run("c1", cut, 90);
            org.junit.Assert.fail();
        } catch (Error expected) {
            // power cut
        }
        assertTrue(once.get());
        assertEquals(GuardRecord.VERIFYING, store.read().phase);
        assertTrue(wanted().sameAs(route.current));
        dev.bootCount++;
        dev.elapsed = 20_000;
        dev.now += 120_000;
        Outcome o = freshProcess().recover();
        assertEquals(Verdict.ROLLED_BACK, o.verdict);
        assertEquals("c1", o.cmdId);
        assertTrue(oldStatic().sameAs(route.current));
        assertFalse(store.exists());
    }

    @Test
    public void secondChangeWhileARecordExistsIsRefused() {
        route.current = oldStatic();
        dev.restoreFailsLeft = 99;
        guard.run("c1", change(wanted()), 30);
        Outcome o = freshProcess().run("c2", change(EthernetConfig.dhcp()), 30);
        assertEquals(Verdict.BUSY, o.verdict);
        assertEquals(CommandCode.REFUSED, o.verdict.code);
    }

    @Test
    public void noSecretsAreInvolvedTheRecordHoldsOnlyAddresses() throws Exception {
        route.current = oldStatic();
        dev.okFromProbe = 1;
        final AtomicReference<String> raw = new AtomicReference<>();
        route.onWrite = () -> raw.set(com.hmdm.launcher.impressbox.command.StateFiles.read(file));
        guard.run("c1", change(wanted()), 90);
        assertNotNull(raw.get());
        assertFalse(raw.get().contains("192.168.1.20"));
    }

    // --- the plan: refusals before the guard ---------------------------------------------------------------

    private static com.fasterxml.jackson.databind.JsonNode args(String json) throws Exception {
        return new ObjectMapper().readTree(json);
    }

    private static final String GOOD = "{\"mode\":\"static\",\"address\":\"192.168.1.20\",\"prefix\":24,"
            + "\"gateway\":\"192.168.1.1\",\"dns\":[\"1.1.1.1\"],\"verifySeconds\":45}";

    private EthernetClasses.Entry shellClass() {
        return new EthernetClasses.Entry("Lab", "Box", 26, 0, EthernetShellRoute.ID);
    }

    private EthernetRoutes shellRoutes() {
        return new EthernetRoutes().add(new EthernetShellRoute((c, t, m) -> null, "/data/app/x/base.apk"));
    }

    @Test
    public void classNotProvenIsUnsupportedAndNothingIsBuilt() throws Exception {
        EthernetPlan.Prepared p = EthernetPlan.prepare(args(GOOD), null, 29, AdbShell.Level.SHELL, shellRoutes());
        assertNull(p.change);
        assertEquals(CommandCode.UNSUPPORTED, p.refusal.code);
    }

    @Test
    public void badInputIsRefusedBeforeAnything() throws Exception {
        for (String bad : new String[] {
                "{\"mode\":\"static\",\"address\":\"0.0.0.0\",\"prefix\":24,\"gateway\":\"192.168.1.1\",\"dns\":[\"1.1.1.1\"]}",
                "{\"mode\":\"static\",\"address\":\"192.168.1.20\",\"prefix\":24,\"gateway\":\"10.0.0.1\",\"dns\":[\"1.1.1.1\"]}",
                "{\"mode\":\"static\",\"address\":\"192.168.1.255\",\"prefix\":24,\"gateway\":\"192.168.1.1\",\"dns\":[\"1.1.1.1\"]}",
                "{\"mode\":\"static\",\"address\":\"192.168.1.20\",\"prefix\":24,\"gateway\":\"192.168.1.1\",\"dns\":[]}",
                "{\"mode\":\"static\",\"address\":\"192.168.1.20\",\"prefix\":24,\"gateway\":\"192.168.1.1\",\"dns\":[\"224.0.0.1\"]}",
                "{\"mode\":\"static\",\"address\":\"192.168.1.20\",\"prefix\":24,\"gateway\":\"192.168.1.1\",\"dns\":[\"1.1.1.1\"],\"iface\":\"eth0;id\"}",
                "{\"mode\":\"bogus\"}"}) {
            EthernetPlan.Prepared p = EthernetPlan.prepare(args(bad), shellClass(), 29, AdbShell.Level.SHELL, shellRoutes());
            assertNull(bad, p.change);
            assertEquals(bad, CommandCode.BAD_ARGUMENT, p.refusal.code);
        }
    }

    @Test
    public void routeMissingIsUnsupported() throws Exception {
        EthernetClasses.Entry vendor = new EthernetClasses.Entry("Lab", "Box", 26, 0, "hikvision-otap");
        EthernetPlan.Prepared p = EthernetPlan.prepare(args(GOOD), vendor, 33, AdbShell.Level.ROOT, shellRoutes());
        assertNull(p.change);
        assertEquals(CommandCode.UNSUPPORTED, p.refusal.code);
        assertTrue(p.refusal.message, p.refusal.message.contains("hikvision-otap"));
    }

    @Test
    public void shellRouteNeedsAReachableAdbAndRootFromAndroid11() throws Exception {
        assertEquals(CommandCode.NEEDS_PRIVILEGE,
                EthernetPlan.prepare(args(GOOD), shellClass(), 29, AdbShell.Level.NONE, shellRoutes()).refusal.code);
        assertEquals(CommandCode.NEEDS_PRIVILEGE,
                EthernetPlan.prepare(args(GOOD), shellClass(), 30, AdbShell.Level.SHELL, shellRoutes()).refusal.code);
        assertEquals(CommandCode.NEEDS_PRIVILEGE,
                EthernetPlan.prepare(args(GOOD), shellClass(), 33, AdbShell.Level.SHELL, shellRoutes()).refusal.code);
        for (int sdk = 26; sdk <= 29; sdk++) {
            assertNull("shell on " + sdk, EthernetPlan.prepare(args(GOOD), shellClass(), sdk, AdbShell.Level.SHELL,
                    shellRoutes()).refusal);
        }
        for (int sdk : new int[] {26, 29, 30, 31, 33, 34}) {
            assertNull("root on " + sdk, EthernetPlan.prepare(args(GOOD), shellClass(), sdk, AdbShell.Level.ROOT,
                    shellRoutes()).refusal);
        }
    }

    @Test
    public void goodInputBuildsTheGuardedChange() throws Exception {
        EthernetPlan.Prepared p = EthernetPlan.prepare(args(GOOD), shellClass(), 29, AdbShell.Level.SHELL, shellRoutes());
        assertNull(p.refusal);
        assertEquals(NetState.ETHERNET, p.change.kind());
        assertEquals(45, p.verifySeconds);
        EthernetPlan.Prepared dhcp = EthernetPlan.prepare(args("{\"mode\":\"dhcp\"}"), shellClass(), 29, AdbShell.Level.SHELL,
                shellRoutes());
        assertNull(dhcp.refusal);
        assertEquals(0, dhcp.verifySeconds);
    }

    // --- the guard's retry and keep rules apply to ethernetSet too (review-1b H2, U2) ----------------------

    @Test
    public void keepNeedsTwoAnswersAlsoForEthernet() {
        route.current = oldStatic();
        dev.okFromProbe = 1;
        Outcome o = guard.run("c1", change(wanted()), 90);
        assertEquals(Verdict.KEPT, o.verdict);
        assertEquals(2, o.probes);
        assertEquals(2, dev.probes);
    }

    @Test
    public void failedEthernetRestoreIsRetriedInTheProcess() {
        route.current = oldStatic();
        final List<Runnable> tasks = new ArrayList<>();
        final List<Long> delays = new ArrayList<>();
        NetworkGuard g = new NetworkGuard(store, dev, events, (delayMs, task) -> {
            delays.add(delayMs);
            tasks.add(task);
        });
        dev.restoreFailsLeft = 99;
        Outcome o = g.run("c1", change(wanted()), 30);
        assertEquals(Verdict.ROLLBACK_FAILED, o.verdict);
        assertTrue(wanted().sameAs(route.current)); // still on the new address
        assertEquals(Arrays.asList(60_000L), delays);

        dev.restoreFailsLeft = 0;
        tasks.remove(0).run();
        assertTrue(oldStatic().sameAs(route.current));
        assertFalse(store.exists());
        assertEquals(NetworkGuard.EVENT_ROLLED_BACK, events.types.get(events.types.size() - 1));
    }

    // --- review-2 residuals ------------------------------------------------------------------------------

    @Test
    public void shellRouteIsOfferedOnlyWithAdbModeKeep() throws Exception {
        for (AdbShell.Level level : new AdbShell.Level[] {AdbShell.Level.SHELL, AdbShell.Level.ROOT}) {
            EthernetPlan.Prepared off = EthernetPlan.prepare(args(GOOD), shellClass(), 29, level, shellRoutes(), false, null, null);
            assertNull(off.change);
            assertEquals(CommandCode.NEEDS_PRIVILEGE, off.refusal.code);
            assertTrue(off.refusal.message, off.refusal.message.contains("adb_mode=keep"));
            assertNull(EthernetPlan.prepare(args(GOOD), shellClass(), 29, level, shellRoutes(), true, null, null).refusal);
        }
        // a vendor route does not depend on adbd
        EthernetClasses.Entry vendor = new EthernetClasses.Entry("Lab", "Box", 26, 0, "fake");
        EthernetRoutes withFake = new EthernetRoutes().add(new FakeRoute());
        assertNull(EthernetPlan.prepare(args(GOOD), vendor, 29, AdbShell.Level.NONE, withFake, false, null, null).refusal);
    }

    @Test
    public void captureRefusesAStateTheRestoreCouldNotWrite() {
        route.current = EthernetConfig.staticIp("10.0.0.50", 24, "fe80::1", Arrays.asList("10.0.0.2"));
        Outcome o = guard.run("c-v6", change(wanted()), 30);
        assertEquals(Verdict.NOT_STARTED, o.verdict);
        assertEquals(0, route.writes);
        assertFalse(store.exists());

        route.current = EthernetConfig.staticIp("10.0.0.50", 24, "10.0.0.1", Arrays.asList("2001:db8::1"));
        assertEquals(Verdict.NOT_STARTED, guard.run("c-v6dns", change(wanted()), 30).verdict);
        assertEquals(0, route.writes);
    }

    private static final class FakeLink implements EthernetLinkWait.Probe, EthernetLinkWait.Clock {
        long now;
        List<String> addresses = new ArrayList<>();
        long showAtMs = Long.MAX_VALUE;
        String shown;

        @Override
        public List<String> ipv4Addresses(String iface) {
            return now >= showAtMs ? Arrays.asList(shown) : addresses;
        }

        @Override
        public long nowMs() {
            return now;
        }

        @Override
        public void sleep(long ms) {
            now += ms;
        }
    }

    @Test
    public void applyWaitsForTheLinkToShowTheTargetAndKeeps() throws Exception {
        route.current = oldStatic();
        FakeLink link = new FakeLink();
        link.addresses = Arrays.asList("10.0.0.50");
        link.showAtMs = 12_000;
        link.shown = "192.168.1.20";
        dev.okFromProbe = 1;
        Outcome o = guard.run("c-wait", new EthernetChange(route, "eth0", wanted(), link, link), 30);
        assertEquals(Verdict.KEPT, o.verdict);
        assertEquals(12_000, link.now);
    }

    @Test
    public void applyThatTheLinkNeverShowsIsRolledBack() throws Exception {
        route.current = oldStatic();
        FakeLink link = new FakeLink();
        link.addresses = Arrays.asList("10.0.0.50"); // the stored config changed, the live link did not
        Outcome o = guard.run("c-stale", new EthernetChange(route, "eth0", wanted(), link, link), 30);
        assertEquals(Verdict.APPLY_FAILED, o.verdict);
        assertEquals(EthernetLinkWait.TIMEOUT_MS, link.now);
        assertTrue(oldStatic().sameAs(route.current));
        assertFalse(store.exists());
    }
}
