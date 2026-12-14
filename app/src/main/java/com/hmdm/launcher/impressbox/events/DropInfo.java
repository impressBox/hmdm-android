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
package com.hmdm.launcher.impressbox.events;

/** Documents the queue deleted because it was full or its file was damaged. Times are 0 when unknown. */
public final class DropInfo {
    public static final String QUEUE_FULL = "queueFull";
    public static final String CORRUPT_FILE = "corruptFile";

    public final String reason;
    public final long count;
    public final long fromTs;
    public final long toTs;

    public DropInfo(String reason, long count, long fromTs, long toTs) {
        this.reason = reason;
        this.count = count;
        this.fromTs = fromTs;
        this.toTs = toTs;
    }
}
