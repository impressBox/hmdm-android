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
package com.hmdm.launcher.impressbox.guard;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PushIntentRuleTest {

    @Test
    public void launcherExtrasAreProtected() {
        assertTrue(PushIntentRule.isProtectedExtra("com.hmdm.BASE_URL"));
        assertTrue(PushIntentRule.isProtectedExtra("com.hmdm.DEVICE_ID"));
        assertTrue(PushIntentRule.isProtectedExtra("com.impressbox.LOCK_ROTATION"));
    }

    @Test
    public void otherExtrasPass() {
        assertFalse(PushIntentRule.isProtectedExtra("android.intent.extra.TEXT"));
        assertFalse(PushIntentRule.isProtectedExtra("com.hmdmx.foo"));
        assertFalse(PushIntentRule.isProtectedExtra("com.impressboxes.x"));
        assertFalse(PushIntentRule.isProtectedExtra(null));
    }

    @Test
    public void ownPackageIsRecognised() {
        assertTrue(PushIntentRule.targetsOwnPackage("com.hmdm.launcher", "com.hmdm.launcher"));
        assertTrue(PushIntentRule.targetsOwnPackage(" com.hmdm.launcher ", "com.hmdm.launcher"));
        assertFalse(PushIntentRule.targetsOwnPackage("com.hmdm.pager", "com.hmdm.launcher"));
        assertFalse(PushIntentRule.targetsOwnPackage(null, "com.hmdm.launcher"));
    }
}
