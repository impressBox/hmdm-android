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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class EthernetShellRouteTest {

    private static final String APK = "/data/app/~~x==/com.hmdm.launcher-y==/base.apk";

    private static final class Sh implements EthernetShellRoute.Shell {
        final List<String> commands = new ArrayList<>();
        EthernetShellRoute.Result answer;
        Exception throwIt;

        @Override
        public EthernetShellRoute.Result run(String command, int timeoutMs, int maxOutput) throws Exception {
            commands.add(command);
            if (throwIt != null) {
                throw throwIt;
            }
            return answer;
        }
    }

    private static EthernetConfig stat() {
        return EthernetConfig.staticIp("192.168.1.20", 24, "192.168.1.1", Arrays.asList("1.1.1.1", "8.8.8.8"));
    }

    @Test
    public void readRunsTheMainThroughAppProcess() throws Exception {
        Sh sh = new Sh();
        sh.answer = new EthernetShellRoute.Result(0, "some noise\nIBETH " + stat().toJson() + "\n");
        EthernetConfig c = new EthernetShellRoute(sh, APK).read("eth0");
        assertTrue(stat().sameAs(c));
        assertEquals("CLASSPATH=" + APK + " app_process / com.hmdm.launcher.impressbox.netguard.EthernetShellMain get eth0",
                sh.commands.get(0));
    }

    @Test
    public void writeStaticAndDhcpCommandLines() throws Exception {
        Sh sh = new Sh();
        sh.answer = new EthernetShellRoute.Result(0, EthernetShellCodec.okLine() + "\n");
        EthernetShellRoute r = new EthernetShellRoute(sh, APK);
        r.write("eth0", stat());
        r.write("eth1", EthernetConfig.dhcp());
        assertTrue(sh.commands.get(0).endsWith("EthernetShellMain set eth0 static 192.168.1.20 24 192.168.1.1 1.1.1.1,8.8.8.8"));
        assertTrue(sh.commands.get(1).endsWith("EthernetShellMain set eth1 dhcp"));
    }

    @Test
    public void aRestoreCanWriteBackWhatTheDeviceHadEvenWithoutGatewayOrDns() throws Exception {
        Sh sh = new Sh();
        sh.answer = new EthernetShellRoute.Result(0, EthernetShellCodec.okLine());
        new EthernetShellRoute(sh, APK).write("eth0", EthernetConfig.staticIp("10.1.2.3", 32, null, Collections.<String>emptyList()));
        assertTrue(sh.commands.get(0).endsWith("set eth0 static 10.1.2.3 32 - -"));
        String[] args = sh.commands.get(0).substring(sh.commands.get(0).indexOf("EthernetShellMain ") + 18).split(" ");
        EthernetShellCodec.Request q = EthernetShellCodec.decode(args);
        assertNull(q.config.gateway);
        assertTrue(q.config.dns.isEmpty());
    }

    @Test
    public void failuresAreExceptions() throws Exception {
        Sh sh = new Sh();
        EthernetShellRoute r = new EthernetShellRoute(sh, APK);
        sh.answer = new EthernetShellRoute.Result(2, "IBETH {\"error\":\"SecurityException: needs NETWORK_STACK\"}");
        try {
            r.read("eth0");
            fail();
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("SecurityException"));
        }
        sh.answer = new EthernetShellRoute.Result(1, "app_process: not found");
        try {
            r.write("eth0", stat());
            fail();
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("no answer"));
        }
        sh.answer = new EthernetShellRoute.Result(null, "IBETH {\"ok\":true}");
        try {
            r.write("eth0", stat());
            fail();
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("exit"));
        }
        sh.answer = new EthernetShellRoute.Result(0, "IBETH {\"ok\":false}");
        try {
            r.write("eth0", stat());
            fail();
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("not confirmed"));
        }
        sh.answer = new EthernetShellRoute.Result(0, "IBETH {\"foo\":1}");
        try {
            r.read("eth0");
            fail();
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("not a configuration"));
        }
        sh.throwIt = new IllegalStateException("local adb shell: closed");
        try {
            r.read("eth0");
            fail();
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage().contains("closed"));
        }
    }

    @Test
    public void nothingUnsafeReachesTheShell() {
        Sh sh = new Sh();
        try {
            new EthernetShellRoute(sh, "/data/app/x;reboot");
            fail();
        } catch (IllegalArgumentException expected) {
            // refused
        }
        EthernetShellRoute r = new EthernetShellRoute(sh, APK);
        for (String iface : new String[] {"eth0;id", "", "$(x)"}) {
            try {
                r.read(iface);
                fail(iface);
            } catch (Exception expected) {
                assertTrue(expected instanceof IllegalArgumentException);
            }
        }
        try {
            r.write("eth0", EthernetConfig.staticIp("1.2.3.4; reboot", 24, null, Collections.<String>emptyList()));
            fail();
        } catch (Exception expected) {
            assertTrue(expected instanceof IllegalArgumentException);
        }
        assertTrue(sh.commands.isEmpty());
        assertEquals("shell", r.id());
    }

    @Test
    public void codecRoundTripAndBadArguments() {
        EthernetShellCodec.Request q = EthernetShellCodec.decode(new String[] {"set", "eth0", "static", "192.168.1.20", "24",
                "192.168.1.1", "1.1.1.1,8.8.8.8"});
        assertTrue(q.write);
        assertTrue(stat().sameAs(q.config));
        assertFalse(EthernetShellCodec.decode(new String[] {"get", "eth0"}).write);
        assertTrue(EthernetShellCodec.decode(new String[] {"set", "eth0", "dhcp"}).config.dhcp);
        for (String[] bad : new String[][] {{}, {"get"}, {"get", "eth0", "x"}, {"set", "eth0"}, {"set", "eth0", "static", "1.2.3.4"},
                {"set", "eth0", "static", "1.2.3.4", "x", "1.2.3.1", "1.1.1.1"},
                {"set", "eth0", "static", "1.2.3.4;id", "24", "1.2.3.1", "1.1.1.1"}, {"del", "eth0"}, {"get", "e;th"}}) {
            try {
                EthernetShellCodec.decode(bad);
                fail(Arrays.toString(bad));
            } catch (IllegalArgumentException expected) {
                // refused
            }
        }
        assertNull(EthernetShellCodec.lastAnswer(null));
        assertNull(EthernetShellCodec.lastAnswer("nothing\nIBETH not json\n"));
        assertTrue(EthernetShellCodec.errorLine("x").startsWith("IBETH "));
    }
}
