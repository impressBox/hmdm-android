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

import java.util.List;

/**
 * The shell route (L2 on Android 8-10, L3 elsewhere): runs {@link EthernetShellMain} with {@code app_process} over the
 * launcher's local adb shell, as {@code CLASSPATH=<own apk> app_process / <main> get|set ...}. The apk of the launcher is
 * world-readable, so no file is pushed. Pure apart from the {@link Shell} it is given.
 */
public final class EthernetShellRoute implements EthernetRoute {

    public static final String ID = "shell";
    static final int TIMEOUT_MS = 20_000;
    static final int MAX_OUTPUT = 8192;

    /** One shell command run through the local adbd; throws when the shell cannot be reached. */
    public interface Shell {
        Result run(String command, int timeoutMs, int maxOutput) throws Exception;
    }

    public static final class Result {
        public final Integer exitCode;
        public final String text;

        public Result(Integer exitCode, String text) {
            this.exitCode = exitCode;
            this.text = text;
        }
    }

    private final Shell shell;
    private final String apkPath;

    public EthernetShellRoute(Shell shell, String apkPath) {
        if (apkPath == null || !apkPath.matches("/[A-Za-z0-9_./=~+-]+")) {
            throw new IllegalArgumentException("unsafe apk path");
        }
        this.shell = shell;
        this.apkPath = apkPath;
    }

    @Override
    public String id() {
        return ID;
    }

    /** The shell line for the arguments of the main. Every argument is already restricted to digits, letters, dots, commas. */
    String commandLine(List<String> args) {
        StringBuilder sb = new StringBuilder("CLASSPATH=").append(apkPath).append(" app_process / ")
                .append(EthernetShellCodec.MAIN_CLASS);
        for (String a : args) {
            sb.append(' ').append(a);
        }
        return sb.toString();
    }

    @Override
    public EthernetConfig read(String iface) throws Exception {
        JsonNode a = call(EthernetShellCodec.encode(false, iface, null));
        EthernetConfig c = EthernetConfig.fromJson(a);
        if (c == null) {
            throw new IllegalStateException("the answer is not a configuration");
        }
        return c;
    }

    @Override
    public void write(String iface, EthernetConfig config) throws Exception {
        JsonNode a = call(EthernetShellCodec.encode(true, iface, config));
        if (!a.path("ok").asBoolean(false)) {
            throw new IllegalStateException("the set was not confirmed");
        }
    }

    private JsonNode call(List<String> args) throws Exception {
        Result r = shell.run(commandLine(args), TIMEOUT_MS, MAX_OUTPUT);
        JsonNode a = EthernetShellCodec.lastAnswer(r.text);
        if (a == null) {
            throw new IllegalStateException("no answer from app_process (exit " + r.exitCode + ")");
        }
        if (a.has("error")) {
            throw new IllegalStateException(a.path("error").asText());
        }
        if (r.exitCode == null || r.exitCode != 0) {
            throw new IllegalStateException("app_process exit " + r.exitCode);
        }
        return a;
    }
}
