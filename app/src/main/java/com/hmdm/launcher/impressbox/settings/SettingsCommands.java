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
package com.hmdm.launcher.impressbox.settings;

import android.content.Context;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandOutcome;
import com.hmdm.launcher.impressbox.command.CommandRequest;
import com.hmdm.launcher.impressbox.command.CommandResult;
import com.hmdm.launcher.impressbox.command.HandlerRegistry;
import com.hmdm.launcher.json.ServerConfig;

import java.util.HashMap;
import java.util.Map;

/** Android side of {@code setSetting} (docs/launcher-remote-commands.md). The decisions are in {@link SettingsAllowList}. */
public final class SettingsCommands {

    private final Context context;
    /** Launcher keys this command set: key -> value. Tells our override from a value the configuration set. */
    private final Map<String, String> launcherOverrides = new HashMap<>();

    private SettingsCommands(Context context) {
        this.context = context;
    }

    public static void register(Context context, HandlerRegistry registry) {
        SettingsCommands c = new SettingsCommands(context.getApplicationContext());
        registry.register("setSetting", c::setSetting);
    }

    static CommandCode codeOf(SettingsAllowList.Verdict v) {
        switch (v) {
            case ALLOW: return CommandCode.OK;
            case BAD_VALUE: return CommandCode.BAD_ARGUMENT;
            case UNSUPPORTED: return CommandCode.UNSUPPORTED;
            case NEEDS_PRIVILEGE: return CommandCode.NEEDS_PRIVILEGE;
            default: return CommandCode.REFUSED;
        }
    }

    private CommandOutcome setSetting(CommandRequest r) {
        String ns = r.args.path("namespace").asText("");
        String key = r.args.path("key").asText("");
        String value = r.args.path("value").asText("");
        SettingsAllowList.Decision d = SettingsAllowList.decide(SettingsAllowList.Source.COMMAND, ns, key, value,
                SettingsWriter.caps(context));
        if (!d.allowed()) {
            SettingsWriter.reportRefusal(context, SettingsAllowList.Source.COMMAND, d, r.id, r.actor);
            return CommandOutcome.done(CommandResult.of(codeOf(d.verdict), d.reason));
        }
        String previous = SettingsWriter.read(context, d.namespace, d.key);
        if (isManagedByConfig(d, previous)) {
            return CommandOutcome.done(CommandResult.of(CommandCode.MANAGED_BY_CONFIG,
                    "the HMDM configuration sets " + d.namespace + ":" + d.key));
        }
        boolean ok = SettingsWriter.write(context, d);
        String now = SettingsWriter.read(context, d.namespace, d.key);
        ObjectNode data = CommandResult.newData();
        if (previous != null) {
            data.put("previousValue", previous);
        }
        if (now != null) {
            data.put("value", now);
        }
        if (!ok) {
            return CommandOutcome.done(new CommandResult(CommandCode.FAILED,
                    d.namespace + ":" + d.key + " did not take the value", data));
        }
        if (SettingsAllowList.LAUNCHER.equals(d.namespace)) {
            synchronized (launcherOverrides) {
                launcherOverrides.put(d.key, d.value);
            }
        }
        return CommandOutcome.done(new CommandResult(CommandCode.OK, d.namespace + ":" + d.key + " set", data));
    }

    private boolean isManagedByConfig(SettingsAllowList.Decision d, String current) {
        if (SettingsAllowList.LAUNCHER.equals(d.namespace)) {
            // A value we did not set (or that the configuration has replaced since) belongs to the configuration
            synchronized (launcherOverrides) {
                return current != null && !current.equals(launcherOverrides.get(d.key));
            }
        }
        ServerConfig config = SettingsHelper.getInstance(context).getConfig();
        return config != null && SettingsAllowList.managedByConfig(d.namespace, d.key, config.getAutoBrightness(),
                config.getBrightness(), config.getManageTimeout());
    }
}
