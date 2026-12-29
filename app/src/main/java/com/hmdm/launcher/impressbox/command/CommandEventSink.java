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

import android.content.Context;
import android.util.Log;

import com.hmdm.launcher.Const;
import com.hmdm.launcher.impressbox.ElkLog;
import com.hmdm.launcher.util.RemoteLogger;

import java.util.Map;

/** The Android side of {@link DocumentSink}: documents into the ELK queue, lines into RemoteLogger and logcat. */
final class CommandEventSink {

    private CommandEventSink() {
    }

    static EventSink create(final Context context) {
        return new DocumentSink(new DocumentSink.Documents() {
            @Override
            public void event(String type, String severity, String message, Map<String, Object> payload) {
                ElkLog.event(context, type, severity, message, payload);
            }
        }, new DocumentSink.Lines() {
            @Override
            public void debug(String line) {
                Log.d(Const.LOG_TAG, line);
            }

            @Override
            public void log(int level, String line) {
                RemoteLogger.log(context, level >= EventSink.WARN ? Const.LOG_WARN : Const.LOG_INFO, line);
            }
        });
    }
}
