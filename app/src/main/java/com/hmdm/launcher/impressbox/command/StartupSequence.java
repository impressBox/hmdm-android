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

import java.util.function.Consumer;

/**
 * The steps of the launcher start that finish the work a restart cut off, in their fixed order. Every step is isolated:
 * one that throws is logged and the next still runs. No step may wait for another one's work: the network guard
 * recovery only starts here, and {@link PendingStore#setHold} keeps the generic resolver away from the commands it owns.
 */
public final class StartupSequence {

    public interface Steps {
        /** A player left hidden by an interrupted restart is unhidden. */
        void unhideHiddenPlayer() throws Exception;

        /** Builds the network guard (it sets the hold rule on the pending store). */
        void buildNetworkGuard() throws Exception;

        /** Builds the command runtime; the generic resolver needs it. */
        void buildRuntime() throws Exception;

        /** Starts the network guard recovery in the background. Must return without waiting for it. */
        void startNetworkGuardRecovery() throws Exception;

        /** Answers the pending commands that are due (skipping the held ones); no-op when the runtime did not start. */
        void resolveGeneric() throws Exception;
    }

    private StartupSequence() {
    }

    public static void run(Steps steps, Consumer<String> warn) {
        step("hidden player repair", steps::unhideHiddenPlayer, warn);
        step("network guard build", steps::buildNetworkGuard, warn);
        step("runtime start", steps::buildRuntime, warn);
        step("network guard recovery start", steps::startNetworkGuardRecovery, warn);
        step("pending resolve", steps::resolveGeneric, warn);
    }

    private interface Body {
        void run() throws Exception;
    }

    private static void step(String name, Body body, Consumer<String> warn) {
        try {
            body.run();
        } catch (Throwable e) {
            warn.accept("IBCMD " + name + " failed: " + e);
        }
    }
}
