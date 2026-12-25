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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class HideRestartTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final String PKG = "com.example.player";

    private HiddenPlayerMarker marker() {
        return new HiddenPlayerMarker(new File(tmp.getRoot(), "unhide-pending.txt"));
    }

    /** Records every call; refuses the first {@code refuseUnhides} unhide calls; can die at the hide. */
    private static class FakeHider implements HideRestart.Hider {
        final List<String> calls = new ArrayList<>();
        int refuseUnhides;
        boolean throwRefusals;
        Runnable onHide;
        boolean hidden;

        @Override
        public boolean setHidden(String pkg, boolean h) {
            calls.add((h ? "hide " : "unhide ") + pkg);
            if (h) {
                if (onHide != null) {
                    onHide.run();
                }
                hidden = true;
                return true;
            }
            if (refuseUnhides > 0) {
                refuseUnhides--;
                if (throwRefusals) {
                    throw new IllegalStateException("refused");
                }
                return false;
            }
            hidden = false;
            return true;
        }
    }

    private static final HideRestart.Pause NO_PAUSE = ms -> { };

    @Test
    public void theMarkerIsOnDiskBeforeThePlayerIsHiddenAndClearedAfterTheUnhide() throws Exception {
        HiddenPlayerMarker m = marker();
        FakeHider h = new FakeHider();
        final String[] seenAtHide = new String[1];
        h.onHide = () -> seenAtHide[0] = m.read();
        assertEquals(HideRestart.Result.DONE, HideRestart.hideAndUnhide(m, h, NO_PAUSE, PKG, 3));
        assertEquals(PKG, seenAtHide[0]);
        assertNull(m.read());
        assertFalse(new File(tmp.getRoot(), "unhide-pending.txt").exists());
        assertEquals("[hide com.example.player, unhide com.example.player]", h.calls.toString());
        assertFalse(h.hidden);
    }

    @Test
    public void aCrashBetweenHideAndUnhideLeavesTheMarkerAndTheNextStartUnhides() {
        HiddenPlayerMarker m = marker();
        // the launcher process dies right after the hide: only marker + hide happened
        assertTrue(m.write(PKG));
        FakeHider h = new FakeHider();
        h.hidden = true;
        // next start, a new marker object over the same file
        HiddenPlayerMarker afterRestart = marker();
        assertEquals(PKG, afterRestart.read());
        assertTrue(HideRestart.recover(afterRestart, h, NO_PAUSE, 3));
        assertFalse(h.hidden);
        assertEquals("[unhide com.example.player]", h.calls.toString());
        assertNull(marker().read());
    }

    @Test
    public void startWithoutAMarkerDoesNothing() {
        FakeHider h = new FakeHider();
        assertTrue(HideRestart.recover(marker(), h, NO_PAUSE, 3));
        assertTrue(h.calls.isEmpty());
    }

    @Test
    public void anUnhideRefusedTwiceThenAcceptedSucceedsAndClearsTheMarker() throws Exception {
        HiddenPlayerMarker m = marker();
        FakeHider h = new FakeHider();
        h.refuseUnhides = 2;
        List<Long> pauses = new ArrayList<>();
        assertEquals(HideRestart.Result.DONE, HideRestart.hideAndUnhide(m, h, pauses::add, PKG, 4));
        assertEquals(3, countUnhides(h));
        assertNull(m.read());
        assertFalse(h.hidden);
        assertTrue(pauses.contains(HideRestart.UNHIDE_RETRY_MS));
    }

    @Test
    public void anUnhideThatThrowsIsRetriedToo() throws Exception {
        HiddenPlayerMarker m = marker();
        FakeHider h = new FakeHider();
        h.refuseUnhides = 1;
        h.throwRefusals = true;
        assertEquals(HideRestart.Result.DONE, HideRestart.hideAndUnhide(m, h, NO_PAUSE, PKG, 4));
        assertNull(m.read());
    }

    @Test
    public void anUnhideRefusedEveryTimeFailsAndKeepsTheMarker() throws Exception {
        HiddenPlayerMarker m = marker();
        FakeHider h = new FakeHider();
        h.refuseUnhides = 100;
        assertEquals(HideRestart.Result.UNHIDE_FAILED, HideRestart.hideAndUnhide(m, h, NO_PAUSE, PKG, 4));
        assertEquals(4, countUnhides(h));
        assertEquals(PKG, m.read());
        // the repair at the next start works once the system accepts again
        h.refuseUnhides = 0;
        assertTrue(HideRestart.recover(m, h, NO_PAUSE, 2));
        assertNull(m.read());
    }

    @Test
    public void aHideRefusedStillTriesTheUnhideAndClearsTheMarker() throws Exception {
        HiddenPlayerMarker m = marker();
        FakeHider h = new FakeHider() {
            @Override
            public boolean setHidden(String pkg, boolean hide) {
                if (hide) {
                    calls.add("hide " + pkg);
                    throw new IllegalStateException("refused");
                }
                return super.setHidden(pkg, hide);
            }
        };
        assertEquals(HideRestart.Result.HIDE_REFUSED, HideRestart.hideAndUnhide(m, h, NO_PAUSE, PKG, 3));
        assertNull(m.read());
    }

    @Test
    public void ifTheMarkerCannotBeWrittenNothingIsHidden() throws Exception {
        File notADir = tmp.newFile("blocked");
        HiddenPlayerMarker m = new HiddenPlayerMarker(new File(notADir, "marker")); // parent is a file: cannot write
        FakeHider h = new FakeHider();
        assertEquals(HideRestart.Result.MARKER_FAILED, HideRestart.hideAndUnhide(m, h, NO_PAUSE, PKG, 3));
        assertTrue(h.calls.isEmpty());
    }

    @Test
    public void aDamagedMarkerIsIgnored() throws Exception {
        File f = new File(tmp.getRoot(), "unhide-pending.txt");
        java.nio.file.Files.write(f.toPath(), "unhide pending: not a package!\n".getBytes());
        assertNull(new HiddenPlayerMarker(f).read());
        java.nio.file.Files.write(f.toPath(), "garbage".getBytes());
        assertNull(new HiddenPlayerMarker(f).read());
    }

    private static int countUnhides(FakeHider h) {
        int n = 0;
        for (String c : h.calls) {
            if (c.startsWith("unhide")) {
                n++;
            }
        }
        return n;
    }

    /** The system answers false to "unhide" for a package that is not hidden; isHidden tells the two cases apart. */
    private static class VisibleHider implements HideRestart.Hider {
        final boolean stillHidden;
        int unhides;

        VisibleHider(boolean stillHidden) {
            this.stillHidden = stillHidden;
        }

        @Override
        public boolean setHidden(String pkg, boolean h) {
            if (!h) {
                unhides++;
            }
            return false;
        }

        @Override
        public boolean isHidden(String pkg) {
            return stillHidden;
        }
    }

    @Test
    public void aStaleMarkerForAVisiblePlayerIsClearedAndCountsAsRepaired() {
        HiddenPlayerMarker m = marker();
        assertTrue(m.write(PKG));
        VisibleHider h = new VisibleHider(false);
        assertTrue(HideRestart.recover(m, h, NO_PAUSE, 3));
        assertNull(m.read());
        assertEquals(1, h.unhides);
    }

    @Test
    public void aRefusedUnhideOfAPlayerThatIsReallyHiddenKeepsTheMarker() {
        HiddenPlayerMarker m = marker();
        assertTrue(m.write(PKG));
        VisibleHider h = new VisibleHider(true);
        assertFalse(HideRestart.recover(m, h, NO_PAUSE, 3));
        assertEquals(PKG, m.read());
        assertEquals(3, h.unhides);
    }

    @Test
    public void anUnreadableHiddenStateIsTreatedAsHidden() {
        HiddenPlayerMarker m = marker();
        assertTrue(m.write(PKG));
        HideRestart.Hider h = new HideRestart.Hider() {
            @Override
            public boolean setHidden(String pkg, boolean hidden) {
                return false;
            }

            @Override
            public boolean isHidden(String pkg) {
                throw new SecurityException("no");
            }
        };
        assertFalse(HideRestart.recover(m, h, NO_PAUSE, 2));
        assertEquals(PKG, m.read());
    }
}
