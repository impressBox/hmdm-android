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

import android.content.Context;
import android.os.Build;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.launcher.Const;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.BuildConfig;
import com.hmdm.launcher.impressbox.AdbPolicy;
import com.hmdm.launcher.impressbox.ElkLog;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandOutcome;
import com.hmdm.launcher.impressbox.command.CommandPolicy;
import com.hmdm.launcher.impressbox.command.CommandRequest;
import com.hmdm.launcher.impressbox.command.CommandResult;
import com.hmdm.launcher.impressbox.command.HandlerRegistry;
import com.hmdm.launcher.impressbox.command.player.PlayerCommands;
import com.hmdm.launcher.impressbox.command.player.PlayerResolver;
import com.hmdm.launcher.impressbox.events.EventDocuments;
import com.hmdm.launcher.util.RemoteLogger;
import com.hmdm.launcher.util.Utils;

import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Android side of {@code exec} and the push {@code getCapabilities} (docs/launcher-remote-commands.md). The decisions
 * are in the pure classes of this package. Also plugs the L2 force-stop into the player commands.
 *
 * {@code exec} runs one allow-listed command through the local adbd, one at a time. Its result carries the exit code, the
 * size, a redacted head of the output and a SHA-256; the whole output is queued as launcher.diag.chunk documents
 * (section "output") before the result. Every command and its outcome is already in the launcher.cmd.* events.
 */
public final class ShellCommands {

    /** Version of docs/launcher-remote-commands.json that this launcher implements. */
    static final int COMMANDS_CONTRACT_VERSION = 1;

    private final Context context;
    private final HandlerRegistry registry;
    private final ShellPrivilege privilege;
    private final AtomicBoolean busy = new AtomicBoolean();

    private ShellCommands(Context context, HandlerRegistry registry) {
        this.context = context;
        this.registry = registry;
        this.privilege = ShellPrivilege.get(context);
    }

    public static void register(Context context, HandlerRegistry registry) {
        ShellCommands c = new ShellCommands(context.getApplicationContext(), registry);
        registry.register("exec", c::runExec);
        registry.register("getCapabilities", c::runCapabilities);
        PlayerCommands.setForceStopper(c.privilege); // P3.3 restartPlayer method forceStop
    }

    /** The configuration's player package. */
    private String playerPackage() {
        SettingsHelper s = SettingsHelper.getInstance(context);
        return PlayerResolver.resolve(s.getConfig() == null ? null : s.getConfig().getMainApp(), context.getPackageName());
    }

    private CommandOutcome runExec(CommandRequest r) throws Exception {
        JsonNode a = r.args;
        String command = a.path("command").asText("");
        int timeoutSeconds = a.path("timeoutSeconds").asInt(ShellRules.DEFAULT_TIMEOUT_SECONDS);
        int maxOutput = a.path("maxOutputBytes").asInt(ShellRules.DEFAULT_MAX_OUTPUT);
        boolean asRoot = a.path("asRoot").asBoolean(false);

        ExecAllowList.Decision d = new ExecAllowList(playerPackage()).check(command);
        if (!d.allowed) {
            ObjectNode data = CommandResult.newData();
            data.put("reason", d.reason);
            return CommandOutcome.done(new CommandResult(CommandCode.REFUSED, "exec refused: " + d.reason, data));
        }
        if (!busy.compareAndSet(false, true)) {
            return CommandOutcome.done(CommandResult.of(CommandCode.REFUSED, "another exec is still running"));
        }
        try {
            AdbShell.Probe p = privilege.probe();
            if (p.status != AdbShell.Status.OK) {
                return CommandOutcome.done(needs(p));
            }
            if (asRoot && p.level != AdbShell.Level.ROOT) {
                ObjectNode data = CommandResult.newData();
                data.put("needs", "L3");
                data.put("has", ShellRules.levelName(p.level));
                return CommandOutcome.done(new CommandResult(CommandCode.NEEDS_PRIVILEGE,
                        "asRoot needs root, this device's adbd runs as " + ShellRules.levelName(p.level), data));
            }
            ShellResult res;
            try {
                res = privilege.shell().run(command, timeoutSeconds * 1000, maxOutput);
            } catch (AdbException e) {
                if (e.kind == AdbException.Kind.UNREACHABLE || e.kind == AdbException.Kind.UNAUTHORIZED) {
                    return CommandOutcome.done(needs(privilege.shell().probe()));
                }
                return CommandOutcome.done(CommandResult.of(CommandCode.FAILED, "adb: " + e.getMessage()));
            }
            return CommandOutcome.done(finish(r, command, d.tier, p, res));
        } finally {
            busy.set(false);
        }
    }

    private CommandResult finish(CommandRequest r, String command, ExecAllowList.Tier tier, AdbShell.Probe p, ShellResult res)
            throws Exception {
        String text = res.text();
        if (res.output.length > 0) {
            // before the result: the chunks are queued first (docs/launcher-events.md "Chunking" 9)
            java.util.Map<String, String> texts = new java.util.LinkedHashMap<>();
            texts.put("output", text);
            ElkLog.diag(context, r.id, "exec", r.actor, texts,
                    res.truncated ? java.util.Collections.singleton("output") : java.util.Collections.<String>emptySet());
        }
        ObjectNode data = CommandResult.newData();
        if (res.exitCode != null) {
            data.put("exitCode", res.exitCode.intValue());
        }
        data.put("outputBytes", res.totalBytes);
        data.put("truncated", res.truncated);
        data.put("tookMs", res.tookMs);
        data.put("level", ShellRules.levelName(p.level));
        data.put("tier", tier.name().toLowerCase(java.util.Locale.ROOT));
        data.put("sha256", sha256(res.output));
        data.put("timedOut", res.timedOut);
        data.put("output", EventDocuments.redactText(ShellRules.head(text, ShellRules.INLINE_CHARS)));
        RemoteLogger.log(context, Const.LOG_INFO, "IBADB exec by " + r.actor + " exit " + res.exitCode + " bytes " + res.totalBytes);
        if (res.timedOut) {
            return new CommandResult(CommandCode.FAILED, "the command did not finish in time", data);
        }
        return new CommandResult(CommandCode.OK, res.exitCode == null ? "done" : "exit " + res.exitCode, data);
    }

    private static CommandResult needs(AdbShell.Probe p) {
        ObjectNode data = CommandResult.newData();
        data.put("needs", "L2");
        data.put("has", "owner");
        data.put("adb", p.status.name().toLowerCase(java.util.Locale.ROOT));
        String why = p.status == AdbShell.Status.UNAUTHORIZED
                ? "adbd does not accept the launcher's key (adb_keys)"
                : p.status == AdbShell.Status.UNTRUSTED ? "the local ADB peer could not prove it is the system's adbd"
                : p.status == AdbShell.Status.UNREACHABLE ? "adbd is not reachable on this device (ADB closed; adbSession opens it)"
                : "the local ADB does not give a shell: " + p.detail;
        return new CommandResult(CommandCode.NEEDS_PRIVILEGE, "exec needs the shell level: " + why, data);
    }

    private CommandOutcome runCapabilities(CommandRequest r) {
        AdbShell.Probe p = privilege.probe();
        ObjectNode data = CommandResult.newData();
        String level = ShellRules.levelName(p.level);
        data.put("contractVersion", COMMANDS_CONTRACT_VERSION);
        data.put("launcherVersion", BuildConfig.VERSION_NAME);
        data.put("sdk", Build.VERSION.SDK_INT);
        boolean owner = Utils.isDeviceOwner(context);
        data.put("deviceOwner", owner);
        data.put("level", level != null ? level : owner ? "owner" : "none");
        List<String> held = privilege.heldPermissions();
        ArrayNode perms = data.putArray("permissions");
        for (String s : held) {
            perms.add(s);
        }
        ObjectNode adb = data.putObject("adb");
        adb.put("status", p.status.name().toLowerCase(java.util.Locale.ROOT));
        if (p.port > 0) {
            adb.put("port", p.port);
        }
        String key = privilege.publicKeyLine();
        if (key != null) {
            adb.put("publicKey", key); // adb_keys line: the Writer authorises it (P3.9)
        }
        data.putArray("vendorAdapters");
        data.put("adbMode", AdbPolicy.parseMode(SettingsHelper.getInstance(context)
                .getAppPreference(context.getPackageName(), AdbPolicy.SETTING_MODE)).value);
        String remoteShell = SettingsHelper.getInstance(context)
                .getAppPreference(context.getPackageName(), ShellRules.SETTING_REMOTE_SHELL);
        boolean logsAndDump = held.contains("READ_LOGS") && held.contains("DUMP");
        ObjectNode cmds = data.putObject("commands");
        for (CommandPolicy.Entry e : CommandPolicy.all().values()) {
            if (!e.push) {
                continue;
            }
            String why = ShellRules.unavailableReason(e, registry.find(e.name) != null, Build.VERSION.SDK_INT, owner,
                    p.level, logsAndDump, remoteShell);
            ObjectNode c = cmds.putObject(e.name);
            c.put("available", why == null);
            if (why != null) {
                c.put("reason", why);
            }
        }
        return CommandOutcome.done(new CommandResult(CommandCode.OK, "capabilities", data));
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] h = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : h) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }
}
