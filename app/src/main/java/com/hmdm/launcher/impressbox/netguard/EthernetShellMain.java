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

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs inside {@code app_process} as the shell UID (Android 8-10) or uid 0, started by {@link EthernetShellRoute} over
 * the launcher's local adb shell: {@code CLASSPATH=<launcher apk> app_process / <this class> get|set ...}. Calls the
 * hidden {@code IEthernetManager.getConfiguration} / {@code setConfiguration} by reflection and prints one
 * {@code IBETH} line ({@link EthernetShellCodec}). Not a launcher component: it never runs in the launcher process and
 * touches no launcher state. The reflection part cannot run on the JVM; it is proven in the device lab (P4.3d2).
 *
 * <p>Service methods by Android level (docs/ethernet-static-ip.md 3.1): 8.0 {@code getConfiguration()} and
 * {@code setConfiguration(IpConfiguration)}; 9 and later {@code getConfiguration(String)} and
 * {@code setConfiguration(String, IpConfiguration)}. The current IpConfiguration is read first and only its assignment and
 * static part are changed, so its proxy settings stay.</p>
 */
public final class EthernetShellMain {

    private EthernetShellMain() {
    }

    public static void main(String[] args) {
        int code = 0;
        try {
            EthernetShellCodec.Request r = EthernetShellCodec.decode(args);
            Object service = service();
            if (r.write) {
                set(service, r.iface, r.config);
                System.out.println(EthernetShellCodec.okLine());
            } else {
                System.out.println(EthernetShellCodec.configLine(toConfig(get(service, r.iface))));
            }
        } catch (Throwable t) {
            Throwable c = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            System.out.println(EthernetShellCodec.errorLine(c.getClass().getSimpleName() + ": " + c.getMessage()));
            code = 2;
        }
        System.out.flush();
        System.exit(code);
    }

    // ---- service

    private static Object service() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        Object binder = sm.getMethod("getService", String.class).invoke(null, "ethernet");
        if (binder == null) {
            throw new IllegalStateException("no ethernet service on this device");
        }
        Class<?> stub = Class.forName("android.net.IEthernetManager$Stub");
        return stub.getMethod("asInterface", Class.forName("android.os.IBinder")).invoke(null, binder);
    }

    private static Method find(Object service, String name, Class<?>... types) {
        try {
            return service.getClass().getMethod(name, types);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static Object get(Object service, String iface) throws Exception {
        Method m = find(service, "getConfiguration", String.class);
        if (m != null) {
            return m.invoke(service, iface);
        }
        m = find(service, "getConfiguration");
        if (m != null) {
            return m.invoke(service);
        }
        throw new IllegalStateException("no getConfiguration on this Android level");
    }

    private static void set(Object service, String iface, EthernetConfig want) throws Exception {
        Class<?> ipc = Class.forName("android.net.IpConfiguration");
        Object cur = get(service, iface);
        Object cfg = cur != null ? cur : ipc.getConstructor().newInstance();
        Class<?> assignment = Class.forName("android.net.IpConfiguration$IpAssignment");
        @SuppressWarnings({"unchecked", "rawtypes"})
        Object kind = Enum.valueOf((Class<Enum>) assignment, want.dhcp ? "DHCP" : "STATIC");
        ipc.getMethod("setIpAssignment", assignment).invoke(cfg, kind);
        Class<?> staticCls = Class.forName("android.net.StaticIpConfiguration");
        ipc.getMethod("setStaticIpConfiguration", staticCls).invoke(cfg, want.dhcp ? null : buildStatic(staticCls, want));
        Method m = find(service, "setConfiguration", String.class, ipc);
        if (m != null) {
            m.invoke(service, iface, cfg);
            return;
        }
        m = find(service, "setConfiguration", ipc);
        if (m != null) {
            m.invoke(service, cfg);
            return;
        }
        throw new IllegalStateException("no setConfiguration on this Android level");
    }

    private static Object buildStatic(Class<?> staticCls, EthernetConfig want) throws Exception {
        Class<?> link = Class.forName("android.net.LinkAddress");
        Constructor<?> linkCtor = link.getConstructor(InetAddress.class, int.class);
        Object address = linkCtor.newInstance(InetAddress.getByName(want.address), want.prefix);
        InetAddress gateway = want.gateway == null ? null : InetAddress.getByName(want.gateway);
        List<InetAddress> dns = new ArrayList<>();
        for (String d : want.dns) {
            dns.add(InetAddress.getByName(d));
        }
        try {
            Object st = staticCls.getConstructor().newInstance();
            staticCls.getField("ipAddress").set(st, address);
            staticCls.getField("gateway").set(st, gateway);
            @SuppressWarnings("unchecked")
            List<InetAddress> list = (List<InetAddress>) staticCls.getField("dnsServers").get(st);
            list.addAll(dns);
            return st;
        } catch (NoSuchFieldException | NoSuchMethodException e) {
            // newer levels: the builder
            Class<?> bc = Class.forName("android.net.StaticIpConfiguration$Builder");
            Object b = bc.getConstructor().newInstance();
            bc.getMethod("setIpAddress", link).invoke(b, address);
            bc.getMethod("setGateway", InetAddress.class).invoke(b, gateway);
            bc.getMethod("setDnsServers", Iterable.class).invoke(b, dns);
            return bc.getMethod("build").invoke(b);
        }
    }

    // ---- IpConfiguration to EthernetConfig

    private static EthernetConfig toConfig(Object ipConfiguration) throws Exception {
        if (ipConfiguration == null) {
            return EthernetConfig.dhcp();
        }
        Class<?> ipc = ipConfiguration.getClass();
        Object assignment = ipc.getMethod("getIpAssignment").invoke(ipConfiguration);
        Object st = ipc.getMethod("getStaticIpConfiguration").invoke(ipConfiguration);
        if (!"STATIC".equals(String.valueOf(assignment)) || st == null) {
            return EthernetConfig.dhcp();
        }
        Class<?> sc = st.getClass();
        Object link = field(sc, st, "ipAddress", "getIpAddress");
        if (link == null) {
            throw new IllegalStateException("static configuration without an address");
        }
        InetAddress addr = (InetAddress) link.getClass().getMethod("getAddress").invoke(link);
        if (!(addr instanceof Inet4Address)) {
            throw new IllegalStateException("not an IPv4 address");
        }
        int prefix = (Integer) link.getClass().getMethod("getPrefixLength").invoke(link);
        Object gw = field(sc, st, "gateway", "getGateway");
        List<String> dns = new ArrayList<>();
        Object list = field(sc, st, "dnsServers", "getDnsServers");
        if (list instanceof Iterable) {
            for (Object o : (Iterable<?>) list) {
                dns.add(((InetAddress) o).getHostAddress());
            }
        }
        return EthernetConfig.staticIp(addr.getHostAddress(), prefix,
                gw == null ? null : ((InetAddress) gw).getHostAddress(), dns);
    }

    private static Object field(Class<?> c, Object o, String fieldName, String getter) throws Exception {
        try {
            Field f = c.getField(fieldName);
            return f.get(o);
        } catch (NoSuchFieldException e) {
            Method m = c.getMethod(getter);
            return m.invoke(o);
        }
    }
}
