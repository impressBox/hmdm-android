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


package com.hmdm.launcher.impressbox.command.player;

/**
 * restartPlayer HIDE and its repair: marker first, hide, pause, unhide with retries, marker cleared only after the
 * unhide was accepted. The device calls are behind {@link Hider} and {@link Pause}, so this is plain JVM code.
 */
public final class HideRestart {

    public static final int UNHIDE_ATTEMPTS = 4;
    public static final long UNHIDE_RETRY_MS = 500;
    public static final long HIDDEN_MS = 1500;

    private HideRestart() {
    }

    /** {@code setApplicationHidden}: false (or an exception) when the system refused. */
    public interface Hider {
        boolean setHidden(String pkg, boolean hidden);

        /**
         * {@code isApplicationHidden}. Android answers false to "unhide" when the package is already visible, which is not
         * a refusal; this tells the two apart. Not readable: true (assume hidden, so a refusal stays a refusal).
         */
        default boolean isHidden(String pkg) {
            return true;
        }
    }

    public interface Pause {
        void sleep(long ms) throws InterruptedException;
    }

    public enum Result {
        /** Hidden, unhidden, marker cleared. */
        DONE,
        /** The marker could not be written; nothing was hidden. */
        MARKER_FAILED,
        /** The system refused the hide; the player was not killed (unhide was still tried). */
        HIDE_REFUSED,
        /** The unhide never succeeded; the marker stays so the next launcher start repairs it. */
        UNHIDE_FAILED
    }

    /** Hides the player for a moment and unhides it, with the marker written first and cleared last. */
    public static Result hideAndUnhide(HiddenPlayerMarker marker, Hider hider, Pause pause, String pkg, int attempts)
            throws InterruptedException {
        if (!marker.write(pkg)) {
            return Result.MARKER_FAILED;
        }
        InterruptedException interrupted = null;
        boolean hideRefused = false;
        try {
            if (hider.setHidden(pkg, true)) {
                pause.sleep(HIDDEN_MS);
            } else {
                hideRefused = true;
            }
        } catch (RuntimeException refused) {
            // the hide may or may not have happened: unhide below either way
            hideRefused = true;
        } catch (InterruptedException e) {
            interrupted = e;
        }
        // the unhide is never skipped, also after an interrupt
        Thread.interrupted();
        boolean ok = unhide(hider, pause, pkg, attempts);
        if (ok) {
            marker.clear();
        }
        if (interrupted != null) {
            throw interrupted;
        }
        if (!ok) {
            return Result.UNHIDE_FAILED;
        }
        return hideRefused ? Result.HIDE_REFUSED : Result.DONE;
    }

    /** Unhides with a few retries. True when the system accepted it. */
    public static boolean unhide(Hider hider, Pause pause, String pkg, int attempts) {
        for (int i = 0; i < attempts; i++) {
            try {
                if (hider.setHidden(pkg, false) || visible(hider, pkg)) {
                    return true;
                }
            } catch (RuntimeException refused) {
                // retry
            }
            if (i + 1 < attempts) {
                try {
                    pause.sleep(UNHIDE_RETRY_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return false;
    }

    // The system said no to the unhide: that is fine when the package is not hidden at all (a stale marker)
    private static boolean visible(Hider hider, String pkg) {
        try {
            return !hider.isHidden(pkg);
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    /**
     * At launcher start (and in the kiosk start path): when a marker is left, the launcher died or the unhide was
     * refused earlier, so unhide now. True when there was nothing to do or the repair worked.
     */
    public static boolean recover(HiddenPlayerMarker marker, Hider hider, Pause pause, int attempts) {
        String pkg = marker.read();
        if (pkg == null) {
            return true;
        }
        if (!unhide(hider, pause, pkg, attempts)) {
            return false;
        }
        marker.clear();
        return true;
    }
}
