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

package com.hmdm.launcher.impressbox.command.diag;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class DiagTextTest {

    @Test
    public void aPackageThatIsNotInstalledIsOneLine() {
        DiagText.PackageFacts p = new DiagText.PackageFacts();
        p.role = "player";
        p.pkg = "com.p";
        List<DiagText.PackageFacts> l = new ArrayList<>();
        l.add(p);
        assertEquals("player: com.p\n  installed: no\n", DiagText.packages(l));
    }

    @Test
    public void anInstalledPackageShowsState() {
        DiagText.PackageFacts p = new DiagText.PackageFacts();
        p.role = "player";
        p.pkg = "com.p";
        p.installed = true;
        p.enabledState = "enabled";
        p.hidden = Boolean.FALSE;
        p.versionName = "1.2";
        p.versionCode = 12;
        List<DiagText.PackageFacts> l = new ArrayList<>();
        l.add(p);
        String s = DiagText.packages(l);
        assertTrue(s, s.contains("  enabled: enabled\n"));
        assertTrue(s, s.contains("  hidden: no\n"));
        assertTrue(s, s.contains("  suspended: unknown\n"));
        assertTrue(s, s.contains("  version: 1.2 (12)\n"));
        assertTrue(s, s.contains("  lastUpdate: unknown\n"));
    }

    @Test
    public void storageListsTheLargestFoldersFirstAndOnlyTheTop() {
        DiagText.VolumeFacts v = new DiagText.VolumeFacts();
        v.name = "data";
        v.path = "/data";
        v.totalBytes = 1L << 30;
        v.freeBytes = 256L << 20;
        List<DiagText.VolumeFacts> vols = new ArrayList<>();
        vols.add(v);
        List<DiagText.FolderSize> f = Arrays.asList(new DiagText.FolderSize("/a", 1L << 20, false),
                new DiagText.FolderSize("/b", 30L << 20, false), new DiagText.FolderSize("/c", 20L << 20, false));
        String s = DiagText.storage(vols, f, 2);
        assertTrue(s, s.startsWith("data: /data free 256.0 MiB of 1.00 GiB (25% free)\n"));
        assertTrue(s, s.contains("  30.0 MiB  /b\n  20.0 MiB  /c\n"));
        assertFalse(s, s.contains("/a"));
    }

    @Test
    public void aPartialFolderGetsAPlus() {
        String s = DiagText.storage(new ArrayList<DiagText.VolumeFacts>(),
                Arrays.asList(new DiagText.FolderSize("/x", 5L << 20, true)), 5);
        assertTrue(s, s.contains("  5.0 MiB+  /x\n"));
    }

    @Test
    public void networkShowsRouteDnsPrivateDnsProxyAndInterfaces() {
        DiagText.NetworkFacts n = new DiagText.NetworkFacts();
        n.activeInterface = "eth0";
        n.activeTransport = "ethernet";
        n.validated = Boolean.TRUE;
        n.defaultRoute = "192.168.1.1 via eth0";
        n.dns.add("8.8.8.8");
        n.dns.add("1.1.1.1");
        n.privateDnsMode = "hostname";
        n.privateDnsHost = "dns.example";
        DiagText.InterfaceFacts i = new DiagText.InterfaceFacts();
        i.name = "lo";
        i.up = true;
        i.mtu = 65536;
        i.addresses.add("127.0.0.1/8");
        n.interfaces.add(i);
        String s = DiagText.network(n);
        assertTrue(s, s.contains("active: eth0 (ethernet), validated: yes\n"));
        assertTrue(s, s.contains("defaultRoute: 192.168.1.1 via eth0\n"));
        assertTrue(s, s.contains("dns: 8.8.8.8, 1.1.1.1\n"));
        assertTrue(s, s.contains("privateDns: hostname dns.example\n"));
        assertTrue(s, s.contains("proxy: none\n"));
        assertTrue(s, s.contains("  lo up mtu 65536 127.0.0.1/8\n"));
    }

    @Test
    public void noNetworkSaysNone() {
        String s = DiagText.network(new DiagText.NetworkFacts());
        assertTrue(s, s.contains("active: none (unknown), validated: unknown\n"));
        assertTrue(s, s.contains("defaultRoute: none\n"));
        assertTrue(s, s.contains("dns: none\n"));
    }

    @Test
    public void permissionsAreGroupedByWho() {
        List<DiagText.PermissionFact> f = new ArrayList<>();
        f.add(new DiagText.PermissionFact("launcher a", "READ_LOGS", DiagText.DENIED));
        f.add(new DiagText.PermissionFact("launcher a", "DUMP", DiagText.GRANTED));
        f.add(new DiagText.PermissionFact("player b", "SYSTEM_ALERT_WINDOW", DiagText.ALLOWED));
        assertEquals("launcher a:\n  READ_LOGS: denied\n  DUMP: granted\nplayer b:\n  SYSTEM_ALERT_WINDOW: allowed\n",
                DiagText.permissions(f));
    }
}
