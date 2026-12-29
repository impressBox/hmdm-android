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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.impressbox.build.ImpressboxSecrets;

import org.junit.Test;

public class ImpressboxSecretsTest {

    @Test
    public void unsignedBuildIsNeverChecked() {
        assertTrue(ImpressboxSecrets.problems(false, null, "", "changeme-x").isEmpty());
    }

    @Test
    public void signedBuildWithRealSecretsPasses() {
        assertTrue(ImpressboxSecrets.problems(true, "r-9f8e7d", "l-1a2b3c", "v-4d5e6f").isEmpty());
    }

    @Test
    public void signedBuildFailsOnUpstreamPlaceholders() {
        assertEquals(3, ImpressboxSecrets.problems(true, ImpressboxSecrets.UPSTREAM_REQUEST_SIGNATURE,
                ImpressboxSecrets.UPSTREAM_LIBRARY_API_KEY, "changeme-anything").size());
    }

    @Test
    public void signedBuildFailsOnAbsentSecrets() {
        assertEquals(3, ImpressboxSecrets.problems(true, null, "", "  ").size());
    }

    @Test
    public void eachSecretIsReportedOnItsOwn() {
        assertEquals(1, ImpressboxSecrets.problems(true, "ok-1", "ok-2", "").size());
        assertEquals(1, ImpressboxSecrets.problems(true, "ok-1", ImpressboxSecrets.UPSTREAM_LIBRARY_API_KEY, "ok-3").size());
    }

    @Test
    public void messagesNeverContainValues() {
        for (String m : ImpressboxSecrets.problems(true, "changeme-C3z9vi54", "x", "y")) {
            assertFalse(m.contains("C3z9vi54"));
        }
    }
}
