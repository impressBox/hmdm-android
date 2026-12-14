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

import java.nio.charset.StandardCharsets;

/** What one shell command gave: exit code (null when it did not finish), output kept up to the cap, and how it went. */
public final class ShellResult {

    /** Null when the command did not finish (timeout) or the shell gave no exit code. */
    public final Integer exitCode;
    /** Stdout and stderr together, at most the cap. */
    public final byte[] output;
    /** All bytes the command wrote, also those past the cap. */
    public final long totalBytes;
    public final boolean truncated;
    public final boolean timedOut;
    public final long tookMs;

    public ShellResult(Integer exitCode, byte[] output, long totalBytes, boolean truncated, boolean timedOut,
                       long tookMs) {
        this.exitCode = exitCode;
        this.output = output;
        this.totalBytes = totalBytes;
        this.truncated = truncated;
        this.timedOut = timedOut;
        this.tookMs = tookMs;
    }

    public String text() {
        return new String(output, StandardCharsets.UTF_8);
    }
}
