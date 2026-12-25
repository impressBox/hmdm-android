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

package com.hmdm.launcher.impressbox.netguard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.hmdm.launcher.impressbox.netguard.WifiRestoreRules.Net;
import com.hmdm.launcher.impressbox.netguard.WifiRestoreRules.Plan;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class WifiRestoreRulesTest {

    private static final String STATE = NetState.wifi("new-net", 3, "home", 12);

    @Test
    public void removesTheAddedNetworkByIdEvenWhenTheListIsEmptyOrHidden() {
        // location off: the list reads empty although the network is there
        Plan empty = WifiRestoreRules.plan(STATE, new ArrayList<Net>(), false);
        assertNull(empty.problem);
        assertTrue(empty.listUnknown);
        assertEquals(Arrays.asList(12), empty.remove);
        assertEquals(3, empty.enable);

        Plan nullList = WifiRestoreRules.plan(STATE, null, true);
        assertTrue(nullList.listUnknown);
        assertEquals(Arrays.asList(12), nullList.remove);
    }

    @Test
    public void anUnknownListWithoutASavedIdCannotBeRestored() {
        String noId = NetState.wifi("new-net", 3, "home", -1);
        Plan p = WifiRestoreRules.plan(noId, new ArrayList<Net>(), false);
        assertNotNull(p.problem);
        assertTrue(p.remove.isEmpty());
        assertNotNull(WifiRestoreRules.plan(noId, null, true).problem);
    }

    @Test
    public void aTrustedEmptyListIsStillRemovedByTheSavedId() {
        Plan p = WifiRestoreRules.plan(STATE, new ArrayList<Net>(), true);
        assertNull(p.problem);
        assertFalse(p.listUnknown);
        assertEquals(Arrays.asList(12), p.remove);
        assertEquals(3, p.enable);
    }

    @Test
    public void removesEveryNetworkOfTheSsidExceptThePreviousOne() {
        List<Net> list = Arrays.asList(new Net(3, "\"new-net\""), new Net(12, "\"new-net\""), new Net(13, "new-net"),
                new Net(4, "\"other\""));
        Plan p = WifiRestoreRules.plan(STATE, list, false);
        assertNull(p.problem);
        assertEquals(Arrays.asList(12, 13), p.remove);
    }

    @Test
    public void theSavedIdIsRemovedEvenWhenItsSsidIsNotShown() {
        List<Net> list = Arrays.asList(new Net(12, "<hidden>"), new Net(4, "\"other\""));
        assertEquals(Arrays.asList(12), WifiRestoreRules.plan(STATE, list, false).remove);
    }

    @Test
    public void noPreviousNetworkMeansNothingToSwitchBackTo() {
        String s = NetState.wifi("new-net", -1, null, 12);
        assertEquals(-1, WifiRestoreRules.plan(s, Collections.singletonList(new Net(12, "\"new-net\"")), true).enable);
    }

    @Test
    public void anUnreadableStateIsAProblemOnlyWhenNothingCanBeFound() {
        Plan p = WifiRestoreRules.plan("garbage", null, false);
        assertNotNull(p.problem);
    }

    @Test
    public void aTrustedEmptyListStillRemovesTheSavedId() {
        Plan p = WifiRestoreRules.plan(STATE, new ArrayList<Net>(), true);
        assertEquals(Arrays.asList(12), p.remove);
        assertFalse(p.listUnknown);
        // a list that lacks the id is no reason to skip the call either
        assertEquals(Arrays.asList(12), WifiRestoreRules.plan(STATE, Collections.singletonList(new Net(4, "\"other\"")), true).remove);
    }

    @Test
    public void aRefusedRemovalIsAcceptedOnlyForANonEmptyListWithoutTheId() {
        List<Net> others = Collections.singletonList(new Net(4, "\"other\""));
        assertTrue(WifiRestoreRules.removalRefusalAcceptable(false, 12, others));
        assertFalse(WifiRestoreRules.removalRefusalAcceptable(false, 4, others));
        assertFalse(WifiRestoreRules.removalRefusalAcceptable(false, 12, new ArrayList<Net>()));
        assertFalse(WifiRestoreRules.removalRefusalAcceptable(false, 12, null));
        assertFalse(WifiRestoreRules.removalRefusalAcceptable(true, 12, others));
    }
}
