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
import com.hmdm.launcher.util.RemoteLogger;

/**
 * Command events through RemoteLogger, lines with the prefix "IBCMD" (see CommandEvents). Debug lines stay in logcat.
 * Replaced by the events queue (docs/launcher-events.json) when that is merged.
 */
final class RemoteLoggerSink implements EventSink {

    private final Context context;

    RemoteLoggerSink(Context context) {
        this.context = context;
    }

    @Override
    public void emit(int level, String line) {
        if (level <= DEBUG) {
            Log.d(Const.LOG_TAG, line);
        } else {
            RemoteLogger.log(context, level >= WARN ? Const.LOG_WARN : Const.LOG_INFO, line);
        }
    }
}
