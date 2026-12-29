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

/**
 * One way to read and write the Ethernet configuration of a device (P4.3d). The guard works on this and does not care
 * how: the shell-UID or root binder call ({@link EthernetShellRoute}), or a vendor adapter in the slot
 * {@link VendorEthernetRoutes} (Hikvision P4.3e, NovaStar after P4.3c). A route must be able to restore: what
 * {@link #read} returns, {@link #write} must be able to put back.
 */
public interface EthernetRoute {

    /** Stable name, kept in the pending record and in the allow-list of device classes. */
    String id();

    /** The current configuration of the interface. Throws when it cannot be read (then nothing is changed). */
    EthernetConfig read(String iface) throws Exception;

    /** Writes the configuration. Throws when the route refused; the caller reads back to prove it. */
    void write(String iface, EthernetConfig config) throws Exception;
}
