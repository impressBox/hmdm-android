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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class PeerProofTest {

    private static final String NONCE = "0123456789abcdef0123456789abcdef";

    /** A shell that really writes settings, as a system adbd does. */
    private static final class RealPeer implements PeerProof.Runner {
        final Map<String, String> settings = new HashMap<>();
        final List<String> commands = new ArrayList<>();
        int putExit = 0;
        int deleteExit = 0;

        @Override
        public Integer exit(String c) {
            commands.add(c);
            String[] p = c.split(" ");
            if (p[1].equals("put")) {
                if (putExit == 0) {
                    settings.put(p[3], p[4]);
                }
                return putExit;
            }
            if (deleteExit == 0) {
                settings.remove(p[3]);
            }
            return deleteExit;
        }
    }

    @Test
    public void aRealPeerIsTrustedAndTheValueIsDeleted() {
        RealPeer peer = new RealPeer();
        PeerProof.Outcome o = PeerProof.verify(peer, settings(peer), () -> NONCE);
        assertTrue(o.trusted);
        assertTrue(o.cleanedUp);
        assertTrue(peer.settings.isEmpty());
        assertEquals("settings put global impressbox_peer_proof " + NONCE, peer.commands.get(0));
        assertEquals("settings delete global impressbox_peer_proof", peer.commands.get(1));
    }

    @Test
    public void aPeerThatOnlyAnswersWithSuccessIsNotTrusted() {
        // speaks the protocol, says exit 0 to everything, writes nothing
        PeerProof.Runner impostor = c -> 0;
        PeerProof.Outcome o = PeerProof.verify(impostor, k -> null, () -> NONCE);
        assertFalse(o.trusted);
    }

    @Test
    public void aPeerThatShowsAWrongValueIsNotTrusted() {
        RealPeer peer = new RealPeer();
        PeerProof.Outcome o = PeerProof.verify(peer, k -> "feedfeedfeedfeedfeedfeedfeedfeed", () -> NONCE);
        assertFalse(o.trusted);
    }

    @Test
    public void aFailedWriteIsNotTrusted() {
        RealPeer peer = new RealPeer();
        peer.putExit = 1;
        assertFalse(PeerProof.verify(peer, settings(peer), () -> NONCE).trusted);
    }

    @Test
    public void aTimedOutWriteIsNotTrusted() {
        assertFalse(PeerProof.verify(c -> null, k -> NONCE, () -> NONCE).trusted);
    }

    @Test
    public void aConnectionErrorIsNotTrusted() {
        PeerProof.Runner broken = c -> {
            throw new AdbException(AdbException.Kind.PROTOCOL, "gone");
        };
        assertFalse(PeerProof.verify(broken, k -> NONCE, () -> NONCE).trusted);
    }

    @Test
    public void aReaderErrorIsNotTrustedAndStillCleansUp() {
        RealPeer peer = new RealPeer();
        PeerProof.Outcome o = PeerProof.verify(peer, k -> {
            throw new IllegalStateException("provider");
        }, () -> NONCE);
        assertFalse(o.trusted);
        assertTrue(peer.settings.isEmpty());
    }

    @Test
    public void aFailedCleanupIsReportedButTheProofStands() {
        RealPeer peer = new RealPeer();
        peer.deleteExit = 1;
        PeerProof.Outcome o = PeerProof.verify(peer, settings(peer), () -> NONCE);
        assertTrue(o.trusted);
        assertFalse(o.cleanedUp);
        assertTrue(o.detail.contains("cleanup failed"));
    }

    @Test
    public void noWriteMeansNoCleanupCommand() {
        RealPeer peer = new RealPeer();
        PeerProof.verify(c -> {
            throw new AdbException(AdbException.Kind.PROTOCOL, "gone");
        }, k -> null, () -> NONCE);
        assertTrue(peer.commands.isEmpty());
    }

    @Test
    public void aBadNonceIsRefusedBeforeAnyCommand() {
        RealPeer peer = new RealPeer();
        assertFalse(PeerProof.verify(peer, settings(peer), () -> "x; reboot").trusted);
        assertFalse(PeerProof.verify(peer, settings(peer), () -> null).trusted);
        assertTrue(peer.commands.isEmpty());
    }

    @Test
    public void nonceIsFreshAndHex() {
        String a = PeerProof.randomNonce();
        assertTrue(a.matches("[0-9a-f]{32}"));
        assertFalse(a.equals(PeerProof.randomNonce()));
    }

    private static PeerProof.Reader settings(RealPeer peer) {
        return peer.settings::get;
    }
}
