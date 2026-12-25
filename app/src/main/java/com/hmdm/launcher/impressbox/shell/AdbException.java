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

import java.io.IOException;

/** Why the local ADB client could not do what it was asked. {@link #kind} tells the caller what to answer. */
public final class AdbException extends IOException {

    public enum Kind {
        /** Nothing listens on the port, or it does not answer in time: ADB is closed on this device. */
        UNREACHABLE,
        /** adbd answered but does not accept the launcher's key. */
        UNAUTHORIZED,
        /** The other end does not speak ADB, or broke the protocol. */
        PROTOCOL,
        /** adbd refused to open the service. */
        REFUSED
    }

    public final Kind kind;

    public AdbException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public AdbException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }
}
