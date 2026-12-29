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

import java.util.HashMap;
import java.util.Map;

/** The handlers by command name. A command in {@link CommandPolicy} without a handler answers UNSUPPORTED. */
public final class HandlerRegistry {

    private final Map<String, CommandHandler> handlers = new HashMap<>();
    private final HandlerRegistry fallback;

    public HandlerRegistry() {
        this(null);
    }

    /** Looks in this registry first, then in {@code fallback}. */
    public HandlerRegistry(HandlerRegistry fallback) {
        this.fallback = fallback;
    }

    public synchronized HandlerRegistry register(String cmd, CommandHandler handler) {
        if (CommandPolicy.get(cmd) == null) {
            throw new IllegalArgumentException("not a command: " + cmd);
        }
        handlers.put(cmd, handler);
        return this;
    }

    public synchronized CommandHandler find(String cmd) {
        CommandHandler h = handlers.get(cmd);
        return h != null || fallback == null ? h : fallback.find(cmd);
    }
}
