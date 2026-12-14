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

import android.content.Context;

/**
 * The slot for vendor adapters (Hikvision OTAP: P4.3e; NovaStar ViPlex: after P4.3c). Empty on purpose: no vendor code
 * until its write is proven on a lab class. An adapter implements {@link EthernetRoute} with a stable id, is added here,
 * and is named by an entry of {@link EthernetClasses}.
 */
public final class VendorEthernetRoutes {

    private VendorEthernetRoutes() {
    }

    public static void addTo(Context context, EthernetRoutes routes) {
        // nothing yet
    }
}
