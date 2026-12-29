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

package com.hmdm.launcher.impressbox.command;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class CommandExecutorTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final ObjectMapper mapper = new ObjectMapper();
    private final List<String> events = new ArrayList<>();
    private final List<Integer> levels = new ArrayList<>();
    private final List<CommandEvent> all = new ArrayList<>();
    private long now = 100_000;
    private int sdk = 34;
    private boolean owner = true;
    private boolean shell = false;
    private HandlerRegistry handlers;
    private CommandExecutor executor;
    private int calls;

    @Before
    public void setUp() {
        handlers = new HandlerRegistry();
        build();
    }

    private void build() {
        DeviceEnv env = new DeviceEnv() {
            @Override
            public int sdk() {
                return sdk;
            }

            @Override
            public boolean has(CommandPolicy.Level level) {
                switch (level) {
                    case NONE:
                        return true;
                    case L0:
                        return owner;
                    case L2:
                        return shell;
                    default:
                        return false;
                }
            }

            @Override
            public String reached() {
                return shell ? "shell" : owner ? "owner" : "none";
            }
        };
        executor = new CommandExecutor(env, () -> now, new LimitTracker(new File(tmp.getRoot(), "limits.txt")),
                new PendingStore(new File(tmp.getRoot(), "pending.json")), e -> {
            levels.add(e.level);
            events.add(e.line);
            all.add(e);
        });
    }

    private CommandRequest req(String cmd, CallerType caller) {
        return new CommandRequest("id-" + (++calls), cmd, mapper.createObjectNode(), "user:1", caller);
    }

    private CommandRequest push(String cmd) {
        return req(cmd, CallerType.PUSH);
    }

    private void ok(String cmd) {
        handlers.register(cmd, r -> CommandOutcome.done(CommandResult.ok("done " + r.cmd)));
    }

    private CommandRequest adb(int minutes) {
        return new CommandRequest("id-" + (++calls), "adbSession", mapper.createObjectNode().put("minutes", minutes),
                "jump:anna", CallerType.PUSH);
    }

    @Test
    public void aCloseOfAnAdbSessionDoesNotUseTheLimitAndIsNotBlockedByIt() {
        ok("adbSession");
        for (int i = 0; i < 6; i++) {
            assertEquals(CommandCode.OK, executor.execute(adb(30), handlers).code);
        }
        CommandResult seventh = executor.execute(adb(30), handlers);
        assertEquals("the limit of 6 an hour is used up", CommandCode.RATE_LIMITED, seventh.code);
        for (int i = 0; i < 10; i++) {
            assertEquals("close " + i, CommandCode.OK, executor.execute(adb(0), handlers).code);
        }
        assertEquals("closes did not take runs", CommandCode.RATE_LIMITED, executor.execute(adb(30), handlers).code);
    }

    @Test
    public void aRefusedCloseDoesNotGiveBackARunOfAnOpen() {
        handlers.register("adbSession", r -> CommandOutcome.done(CommandResult.of(
                r.args.path("minutes").asInt() == 0 ? CommandCode.REFUSED : CommandCode.OK, "x")));
        for (int i = 0; i < 6; i++) {
            executor.execute(adb(30), handlers);
        }
        executor.execute(adb(0), handlers); // refused: refund would remove an open's run if it were not exempt
        assertEquals(CommandCode.RATE_LIMITED, executor.execute(adb(30), handlers).code);
    }

    @Test
    public void anOpenThatIsRefusedStillGivesItsRunBack() {
        handlers.register("adbSession", r -> CommandOutcome.done(CommandResult.of(CommandCode.REFUSED, "adb_mode is off")));
        for (int i = 0; i < 20; i++) {
            assertEquals(CommandCode.REFUSED, executor.execute(adb(30), handlers).code);
        }
    }

    @Test
    public void aConfigurationGateAnswersBeforeThePrivilegeCheck() {
        // exec needs L2, the device has none, and the switch is off: the switch is what the caller must hear about
        executor = new CommandExecutor(new DeviceEnv() {
            @Override
            public int sdk() {
                return 34;
            }

            @Override
            public boolean has(CommandPolicy.Level level) {
                return level == CommandPolicy.Level.NONE;
            }

            @Override
            public String reached() {
                return "none";
            }

            @Override
            public CommandResult gate(String cmd) {
                return "exec".equals(cmd) ? CommandResult.of(CommandCode.MANAGED_BY_CONFIG, "switched off") : null;
            }
        }, () -> now, new LimitTracker(new File(tmp.getRoot(), "limits.txt")),
                new PendingStore(new File(tmp.getRoot(), "pending.json")), e -> events.add(e.line));
        handlers.register("exec", r -> CommandOutcome.done(CommandResult.ok("ran")));
        assertEquals(CommandCode.MANAGED_BY_CONFIG, executor.execute(push("exec"), handlers).code);
    }

    @Test
    public void unknownCommandIsUnknown() {
        assertEquals(CommandCode.UNKNOWN_COMMAND, executor.execute(push("rm"), handlers).code);
    }

    @Test
    public void aPushOnlyCommandIsUnknownThroughTheLocalApi() {
        ok("startPlayer");
        assertEquals(CommandCode.UNKNOWN_COMMAND, executor.execute(req("startPlayer", CallerType.LOCAL_API), handlers).code);
        assertEquals(CommandCode.OK, executor.execute(push("startPlayer"), handlers).code);
    }

    @Test
    public void aCommandWithoutHandlerIsUnsupported() {
        CommandResult r = executor.execute(push("reboot"), handlers);
        assertEquals(CommandCode.UNSUPPORTED, r.code);
        assertTrue(r.message.contains("not implemented"));
    }

    @Test
    public void everyCommandOfThePolicyIsUnsupportedWithoutHandler() {
        for (CommandPolicy.Entry e : CommandPolicy.all().values()) {
            // A command that is local-API only (setDeviceId) is asked the way its caller asks
            CommandRequest request = e.push ? push(e.name) : req(e.name, CallerType.LOCAL_API);
            assertEquals(e.name, CommandCode.UNSUPPORTED, executor.execute(request, handlers).code);
        }
    }

    @Test
    public void oldAndroidIsUnsupported() {
        ok("setTime");
        sdk = 27;
        assertEquals(CommandCode.UNSUPPORTED, executor.execute(push("setTime"), handlers).code);
        sdk = 28;
        assertEquals(CommandCode.OK, executor.execute(push("setTime"), handlers).code);
    }

    @Test
    public void notOwnerIsNotDeviceOwner() {
        ok("reboot");
        owner = false;
        assertEquals(CommandCode.NOT_DEVICE_OWNER, executor.execute(push("reboot"), handlers).code);
    }

    @Test
    public void missingShellNeedsPrivilegeWithTheLevels() {
        ok("exec");
        CommandResult r = executor.execute(push("exec"), handlers);
        assertEquals(CommandCode.NEEDS_PRIVILEGE, r.code);
        assertEquals("L2", r.data.get("needs").asText());
        assertEquals("owner", r.data.get("has").asText());
        shell = true;
        assertEquals(CommandCode.OK, executor.execute(push("exec"), handlers).code);
    }

    @Test
    public void limitIsEnforcedAndSaysWhenItFrees() {
        ok("reboot");
        for (int i = 0; i < 3; i++) {
            assertEquals(CommandCode.OK, executor.execute(push("reboot"), handlers).code);
        }
        now += 10;
        CommandResult r = executor.execute(push("reboot"), handlers);
        assertEquals(CommandCode.RATE_LIMITED, r.code);
        assertEquals(86400 - 10, r.data.get("retryAfterSeconds").asLong());
        assertEquals(3, calls - 1);
    }

    @Test
    public void localApiAndPushShareOneCounter() {
        ok("setTimeZone");
        for (int i = 0; i < 6; i++) {
            assertEquals(CommandCode.OK, executor.execute(req("setTimeZone", CallerType.LOCAL_API), handlers).code);
            assertEquals(CommandCode.OK, executor.execute(push("setTimeZone"), handlers).code);
        }
        assertEquals(CommandCode.RATE_LIMITED, executor.execute(push("setTimeZone"), handlers).code);
        assertEquals(CommandCode.RATE_LIMITED, executor.execute(req("setTimeZone", CallerType.LOCAL_API), handlers).code);
    }

    @Test
    public void limitSurvivesARestart() {
        ok("reboot");
        for (int i = 0; i < 3; i++) {
            executor.execute(push("reboot"), handlers);
        }
        build(); // new process: new tracker over the same file
        assertEquals(CommandCode.RATE_LIMITED, executor.execute(push("reboot"), handlers).code);
    }

    @Test
    public void refusalsDoNotUseALimit() {
        handlers.register("setTimeZone", r -> CommandOutcome.done(CommandResult.of(CommandCode.MANAGED_BY_CONFIG, "fixed")));
        for (int i = 0; i < 40; i++) {
            assertEquals(CommandCode.MANAGED_BY_CONFIG, executor.execute(push("setTimeZone"), handlers).code);
        }
        owner = false;
        for (int i = 0; i < 40; i++) {
            assertEquals(CommandCode.NOT_DEVICE_OWNER, executor.execute(push("setTimeZone"), handlers).code);
        }
    }

    @Test
    public void failureUsesTheLimit() {
        handlers.register("reboot", r -> CommandOutcome.done(CommandResult.of(CommandCode.FAILED, "x")));
        for (int i = 0; i < 3; i++) {
            assertEquals(CommandCode.FAILED, executor.execute(push("reboot"), handlers).code);
        }
        assertEquals(CommandCode.RATE_LIMITED, executor.execute(push("reboot"), handlers).code);
    }

    @Test
    public void minIntervalOfRestartPlayer() {
        ok("restartPlayer");
        assertEquals(CommandCode.OK, executor.execute(push("restartPlayer"), handlers).code);
        now += 60;
        CommandResult r = executor.execute(push("restartPlayer"), handlers);
        assertEquals(CommandCode.RATE_LIMITED, r.code);
        assertEquals(60, r.data.get("retryAfterSeconds").asLong());
    }

    @Test
    public void exceptionsBecomeCodes() {
        handlers.register("setTime", r -> {
            throw new SecurityException("no");
        });
        handlers.register("setAutoTime", r -> {
            throw new IllegalStateException("boom");
        });
        assertEquals(CommandCode.REFUSED, executor.execute(push("setTime"), handlers).code);
        CommandResult f = executor.execute(push("setAutoTime"), handlers);
        assertEquals(CommandCode.FAILED, f.code);
        assertTrue(f.message.contains("IllegalStateException"));
    }

    @Test
    public void eventsAreStartedThenResultWithIdAndActor() throws Exception {
        ok("reboot");
        executor.execute(push("reboot"), handlers);
        assertEquals(2, events.size());
        assertTrue(events.get(0).startsWith("IBCMD started {"));
        assertTrue(events.get(1).startsWith("IBCMD result {"));
        assertEquals("id-1", mapper.readTree(events.get(1).substring("IBCMD result ".length())).get("id").asText());
        assertEquals("user:1", mapper.readTree(events.get(1).substring("IBCMD result ".length())).get("actor").asText());
        assertEquals(0, mapper.readTree(events.get(1).substring("IBCMD result ".length())).get("code").asInt());
    }

    @Test
    public void aRefusalHasOnlyAResultEvent() {
        owner = false;
        ok("reboot");
        executor.execute(push("reboot"), handlers);
        assertEquals(1, events.size());
        assertTrue(events.get(0).startsWith("IBCMD result {"));
        assertEquals(Integer.valueOf(EventSink.WARN), levels.get(0));
    }

    @Test
    public void readOnlyCommandThatWorkedStaysInLogcat() {
        ok("getStatus");
        executor.execute(req("getStatus", CallerType.LOCAL_API), handlers);
        assertEquals("received, started, result", 3, events.size());
        for (Integer level : levels) {
            assertEquals(Integer.valueOf(EventSink.DEBUG), level);
        }
    }

    @Test
    public void startedEventCarriesArgumentsWithSecretsHidden() throws Exception {
        ok("wifiAdd");
        ObjectNode args = mapper.createObjectNode();
        args.put("ssid", "lab");
        args.put("passphrase", "hunter2");
        executor.execute(new CommandRequest("id-x", "wifiAdd", args, "user:1", CallerType.PUSH), handlers);
        assertTrue(events.get(0).contains("\"ssid\":\"lab\""));
        assertFalse(events.get(0).contains("hunter2"));
        assertTrue(events.get(0).contains("\"passphrase\":\"***\""));
    }

    @Test
    public void aPendingCommandSendsNoResultNowAndOneAfterTheBoot() throws Exception {
        handlers.register("reboot", r -> CommandOutcome.awaitingReboot(41, now + 300));
        CommandResult first = executor.execute(push("reboot"), handlers);
        assertEquals(CommandCode.OK, first.code);
        assertEquals("only started", 1, events.size());
        assertTrue(events.get(0).startsWith("IBCMD started"));

        build(); // the device rebooted: new process, same disk
        now += 120;
        assertEquals(0, executor.resolvePending(41));
        assertEquals(1, executor.resolvePending(42));
        assertEquals(2, events.size());
        String line = events.get(1);
        assertTrue(line.startsWith("IBCMD result {"));
        assertEquals("id-1", mapper.readTree(line.substring("IBCMD result ".length())).get("id").asText());
        assertEquals(42, mapper.readTree(line.substring("IBCMD result ".length())).get("data").get("bootCount").asInt());
        assertEquals("not sent twice", 0, executor.resolvePending(43));
    }

    @Test
    public void aPendingCommandThatCannotBeKeptFailsNow() throws Exception {
        File blocker = tmp.newFile("blocker");
        executor = new CommandExecutor(new DeviceEnv() {
            public int sdk() {
                return 34;
            }

            public boolean has(CommandPolicy.Level l) {
                return true;
            }

            public String reached() {
                return "owner";
            }
        }, () -> now, new LimitTracker(new File(tmp.getRoot(), "l.txt")),
                new PendingStore(new File(blocker, "pending.json")), e -> events.add(e.line));
        handlers.register("reboot", r -> CommandOutcome.awaitingReboot(1, now + 300));
        assertEquals(CommandCode.FAILED, executor.execute(push("reboot"), handlers).code);
    }

    @Test
    public void fallbackRegistryIsUsedAndOwnHandlerWins() {
        HandlerRegistry shared = new HandlerRegistry();
        shared.register("getStatus", r -> CommandOutcome.done(CommandResult.ok("shared")));
        HandlerRegistry own = new HandlerRegistry(shared);
        assertEquals("shared", executor.execute(push("getStatus"), own).message);
        own.register("getStatus", r -> CommandOutcome.done(CommandResult.ok("own")));
        assertEquals("own", executor.execute(push("getStatus"), own).message);
    }

    @Test
    public void resultMessageAndDataAreBounded() {
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 3000; i++) {
            big.append("x");
        }
        ObjectNode data = mapper.createObjectNode();
        data.put("blob", big.toString() + big + big + big + big + big + big);
        CommandResult r = new CommandResult(CommandCode.OK, big.toString(), data);
        assertEquals(CommandResult.MAX_MESSAGE, r.message.length());
        assertTrue(r.data.get("truncated").asBoolean());
    }

    @Test
    public void documentsCarryCmdIdActorViaAndResultCode() throws Exception {
        ok("reboot");
        executor.execute(push("reboot"), handlers);
        assertEquals(2, all.size());
        CommandEvent started = all.get(0);
        assertEquals("launcher.cmd.started", started.type);
        assertEquals("id-1", started.payload.get("cmdId"));
        assertEquals("reboot", started.payload.get("cmd"));
        assertEquals("user:1", started.payload.get("actor"));
        assertEquals("push", started.payload.get("via"));
        CommandEvent result = all.get(1);
        assertEquals("launcher.cmd.result", result.type);
        assertEquals("info", result.severity);
        assertEquals("id-1", result.payload.get("cmdId"));
        assertEquals(0, result.payload.get("code"));
        assertEquals("OK", result.payload.get("codeName"));
        assertEquals("done reboot", result.payload.get("message"));
        assertTrue(((Long) result.payload.get("durationMs")) >= 0);
        assertTrue(result.logLine);
        assertFalse("started has no devicelog line", started.logLine);
    }

    @Test
    public void aLocalApiCommandAlsoGivesReceivedWithItsCaller() {
        ok("setTimeZone");
        executor.execute(new CommandRequest("id-9", "setTimeZone", mapper.createObjectNode().put("zone", "UTC"),
                "localApi:com.impressplayer", CallerType.LOCAL_API), handlers);
        assertEquals(3, all.size());
        CommandEvent received = all.get(0);
        assertEquals("launcher.cmd.received", received.type);
        assertEquals("localApi", received.payload.get("via"));
        assertEquals("com.impressplayer", received.payload.get("caller"));
        assertFalse(received.payload.containsKey("iat"));
        assertFalse(received.logLine);
    }

    @Test
    public void aRefusalResultIsAWarnDocumentWithItsCode() {
        owner = false;
        ok("reboot");
        executor.execute(push("reboot"), handlers);
        assertEquals(1, all.size());
        assertEquals("warn", all.get(0).severity);
        assertEquals("NOT_DEVICE_OWNER", all.get(0).payload.get("codeName"));
    }

    @Test
    public void aFailedResultIsAnErrorDocument() {
        handlers.register("reboot", r -> CommandOutcome.done(CommandResult.of(CommandCode.FAILED, "x")));
        executor.execute(push("reboot"), handlers);
        assertEquals("error", all.get(1).severity);
    }

    @Test
    public void aSecretArgumentNeverReachesAnyDocument() throws Exception {
        ok("wifiAdd");
        ObjectNode args = mapper.createObjectNode();
        args.put("ssid", "lab");
        args.put("passphrase", "hunter2");
        executor.execute(new CommandRequest("id-x", "wifiAdd", args, "user:1", CallerType.LOCAL_API), handlers);
        for (CommandEvent e : all) {
            assertFalse(e.payload.toString(), e.payload.toString().contains("hunter2"));
            assertFalse(e.line, e.line.contains("hunter2"));
        }
        java.util.Map<?, ?> a = (java.util.Map<?, ?>) all.get(0).payload.get("args");
        assertEquals("***", a.get("passphrase"));
        assertEquals("lab", a.get("ssid"));
    }

    @Test
    public void aPendingResultIsConfirmedByEffectAndKeepsVia() throws Exception {
        handlers.register("reboot", r -> CommandOutcome.awaitingReboot(41, now + 300));
        executor.execute(push("reboot"), handlers);
        build();
        now += 120;
        assertEquals(1, executor.resolvePending(42));
        CommandEvent result = all.get(all.size() - 1);
        assertEquals("launcher.cmd.result", result.type);
        assertEquals("id-1", result.payload.get("cmdId"));
        assertEquals("user:1", result.payload.get("actor"));
        assertEquals("push", result.payload.get("via"));
        assertEquals(Boolean.TRUE, result.payload.get("confirmedByEffect"));
        assertEquals(120_000L, result.payload.get("durationMs"));
    }
    // ---- impressBox P6.1: first aid is a third caller, for the two player commands only

    @Test
    public void firstAidMayRunStartAndRestartPlayerWithItsActorAndTheSharedLimit() {
        ok("startPlayer");
        ok("restartPlayer");
        assertEquals(CommandCode.OK, executor.execute(req("startPlayer", CallerType.FIRST_AID), handlers).code);
        assertEquals(CommandCode.OK, executor.execute(req("restartPlayer", CallerType.FIRST_AID), handlers).code);
        // a push command uses the same limit: 12 startPlayer an hour in all
        for (int i = 0; i < 11; i++) {
            assertEquals(CommandCode.OK, executor.execute(push("startPlayer"), handlers).code);
        }
        assertEquals(CommandCode.RATE_LIMITED, executor.execute(req("startPlayer", CallerType.FIRST_AID), handlers).code);
    }

    @Test
    public void firstAidCannotRunAnythingElse() {
        for (String cmd : new String[] {"reboot", "exec", "adbSession", "setSetting", "collectDiag", "getStatus", "wifiAdd"}) {
            ok(cmd);
            CommandResult r = executor.execute(req(cmd, CallerType.FIRST_AID), handlers);
            assertEquals(cmd, CommandCode.UNKNOWN_COMMAND, r.code);
        }
    }

    @Test
    public void firstAidIsHeldByTheDeviceOwnerCheckLikeAPush() {
        ok("startPlayer");
        owner = false;
        build();
        assertEquals(CommandCode.NOT_DEVICE_OWNER, executor.execute(req("startPlayer", CallerType.FIRST_AID), handlers).code);
    }

    @Test
    public void thePolicyListsOnlyThePlayerCommandsForFirstAid() {
        assertTrue(CommandPolicy.firstAidAllowed("startPlayer"));
        assertTrue(CommandPolicy.firstAidAllowed("restartPlayer"));
        assertFalse(CommandPolicy.firstAidAllowed("reboot"));
        assertFalse(CommandPolicy.firstAidAllowed(null));
    }

    @Test
    public void theActionOfAPendingCommandStartsOnlyAfterTheRecordIsOnDisk() {
        final boolean[] recordWasThere = new boolean[1];
        final File pendingFile = new File(tmp.getRoot(), "pending.json");
        handlers.register("reboot", r -> CommandOutcome.awaitingReboot(41, now + 300).thenAfterRecord(
                () -> recordWasThere[0] = new PendingStore(pendingFile).all().size() == 1));
        assertEquals(CommandCode.OK, executor.execute(push("reboot"), handlers).code);
        assertTrue("the record was written before the action", recordWasThere[0]);
    }

    @Test
    public void aRecordThatCannotBeKeptNeverStartsTheAction() throws Exception {
        File blocker = tmp.newFile("blocker2");
        executor = new CommandExecutor(new DeviceEnv() {
            public int sdk() {
                return 34;
            }

            public boolean has(CommandPolicy.Level l) {
                return true;
            }

            public String reached() {
                return "owner";
            }
        }, () -> now, new LimitTracker(new File(tmp.getRoot(), "l2.txt")),
                new PendingStore(new File(blocker, "pending.json")), e -> events.add(e.line));
        final boolean[] started = new boolean[1];
        handlers.register("reboot", r -> CommandOutcome.awaitingReboot(1, now + 300).thenAfterRecord(() -> started[0] = true));
        assertEquals(CommandCode.FAILED, executor.execute(push("reboot"), handlers).code);
        assertFalse("no record, no reboot", started[0]);
    }

    @Test
    public void anActionThatFailsToStartEndsTheCommandAndDropsTheRecord() {
        handlers.register("reboot", r -> CommandOutcome.awaitingReboot(41, now + 300).thenAfterRecord(() -> {
            throw new IllegalStateException("no thread");
        }));
        assertEquals(CommandCode.FAILED, executor.execute(push("reboot"), handlers).code);
        assertEquals("the record is gone, a later reboot is not blocked", 0, executor.resolvePending(41));
    }

    @Test
    public void aRebootThatNeverComesIsResolvedFailedAtItsDeadlineWithoutARestart() {
        final List<Long> delays = new ArrayList<>();
        final List<Runnable> tasks = new ArrayList<>();
        executor.setDeadlineTimer((d, t) -> {
            delays.add(d);
            tasks.add(t);
        }, () -> BootSnapshot.countOnly(41));
        handlers.register("reboot", r -> CommandOutcome.awaitingReboot(41, now + 300));
        assertEquals(CommandCode.OK, executor.execute(push("reboot"), handlers).code);
        assertEquals(1, delays.size());
        assertEquals(301L, (long) delays.get(0));
        int before = events.size();
        now += 301; // the deadline passed; nothing rebooted
        tasks.get(0).run();
        assertEquals(before + 1, events.size());
        assertTrue(events.get(events.size() - 1).contains("no new boot before the deadline"));
        tasks.get(0).run();
        assertEquals("sent once", before + 1, events.size());
    }

    @Test
    public void anErrorInAHandlerEndsOnlyThatCommand() {
        handlers.register("reboot", r -> {
            throw new NoClassDefFoundError("android/x/Y");
        });
        ok("getStatus");
        assertEquals(CommandCode.FAILED, executor.execute(push("reboot"), handlers).code);
        assertEquals(CommandCode.OK, executor.execute(push("getStatus"), handlers).code);
    }

    @Test
    public void getStatusFromTheLocalApiNeverHitsTheHourlyLimitButThePushPathDoes() {
        ok("getStatus");
        for (int i = 0; i < 100; i++) {
            assertEquals(CommandCode.OK, executor.execute(req("getStatus", CallerType.LOCAL_API), handlers).code);
        }
        for (int i = 0; i < 60; i++) {
            assertEquals(CommandCode.OK, executor.execute(push("getStatus"), handlers).code);
        }
        assertEquals(CommandCode.RATE_LIMITED, executor.execute(push("getStatus"), handlers).code);
        assertEquals("the local API stays free", CommandCode.OK,
                executor.execute(req("getStatus", CallerType.LOCAL_API), handlers).code);
    }
}
