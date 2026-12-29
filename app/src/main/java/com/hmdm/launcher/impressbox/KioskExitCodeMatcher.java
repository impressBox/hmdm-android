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

/**
 * The digits typed on the remote control so far, and whether they end with the kiosk exit code
 * (pure Java, JVM-tested; KioskExitCode feeds it). Not thread-safe: the caller synchronizes.
 */
final class KioskExitCodeMatcher {

    /** Digits typed further apart than this start a new code. */
    static final long MAX_GAP_MS = 3000;

    private final StringBuilder typed = new StringBuilder();
    private long lastDigitTime = 0;

    /** Adds one digit typed at nowMs (a monotonic clock); true when it completed the code. */
    boolean onDigit(char digit, long nowMs, String code) {
        if (nowMs - lastDigitTime > MAX_GAP_MS) {
            typed.setLength(0);
        }
        lastDigitTime = nowMs;
        typed.append(digit);
        if (typed.length() > KioskExitCodeRule.MAX_LENGTH) {
            typed.delete(0, typed.length() - KioskExitCodeRule.MAX_LENGTH);
        }
        if (code != null && !code.isEmpty() && endsWith(typed, code)) {
            typed.setLength(0);
            return true;
        }
        return false;
    }

    private static boolean endsWith(CharSequence s, String suffix) {
        int offset = s.length() - suffix.length();
        if (offset < 0) {
            return false;
        }
        for (int i = 0; i < suffix.length(); i++) {
            if (s.charAt(offset + i) != suffix.charAt(i)) {
                return false;
            }
        }
        return true;
    }
}
