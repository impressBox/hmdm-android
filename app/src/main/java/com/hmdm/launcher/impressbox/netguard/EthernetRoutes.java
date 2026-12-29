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

import java.util.LinkedHashMap;
import java.util.Map;

/** The routes this launcher process knows, by id. Which route a device class may use is {@link EthernetClasses}. */
public final class EthernetRoutes {

    private final Map<String, EthernetRoute> byId = new LinkedHashMap<>();

    public EthernetRoutes add(EthernetRoute route) {
        byId.put(route.id(), route);
        return this;
    }

    /** Null when no such route is present. */
    public EthernetRoute find(String id) {
        return id == null ? null : byId.get(id);
    }
}
