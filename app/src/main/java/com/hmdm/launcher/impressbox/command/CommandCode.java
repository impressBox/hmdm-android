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

/** Result codes of docs/launcher-remote-commands.json (0-8 are those of the local API). */
public enum CommandCode {
    OK(0), CALLER_NOT_ALLOWED(1), UNKNOWN_COMMAND(2), BAD_ARGUMENT(3), NOT_DEVICE_OWNER(4), UNSUPPORTED(5),
    MANAGED_BY_CONFIG(6), REFUSED(7), FAILED(8), EXPIRED(9), DUPLICATE(10), BAD_SIGNATURE(11),
    NEEDS_PRIVILEGE(12), RATE_LIMITED(13), ROLLED_BACK(14), WRONG_DEVICE(15);

    public final int number;

    CommandCode(int number) {
        this.number = number;
    }
}
