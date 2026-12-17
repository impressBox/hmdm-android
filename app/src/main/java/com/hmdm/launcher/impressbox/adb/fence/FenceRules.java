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
package com.hmdm.launcher.impressbox.adb.fence;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the shell text that loads, or removes, the packet-filter rules which restrict the adbd TCP port to
 * loopback and the VPN. Pure Java, no Android and no root here: the text goes to a {@link RootExecutor}.
 *
 * <p>Own chains only, so the system's chains are untouched. Each chain is loaded whole with
 * {@code iptables-restore -w --noflush} (naming a chain there empties and refills it), the two jumps are added
 * only when {@code -C} says they are missing, and every call carries {@code -w}. So running the same script twice
 * gives the same result and is not an error.
 */
public final class FenceRules {

    public static final String CHAIN_IN = "ibx_adb_in";
    public static final String CHAIN_OUT = "ibx_adb_out";
    public static final String CHAIN_IN6 = "ibx_adb_in6";
    /** Default canary ports, in the private range; the caller may choose others (they must not be adbd ports). */
    public static final int DEFAULT_CANARY_IN = 47155;
    public static final int DEFAULT_CANARY_LOCAL = 47156;
    private static final String EOF_V4 = "IBX_FENCE_V4_EOF";
    private static final String EOF_V6 = "IBX_FENCE_V6_EOF";

    private FenceRules() {
    }

    /** What the builder needs. The ports are the adbd ports (ShellRules.ports) and the two canary ports. */
    public static final class Params {
        public final FenceMode mode;
        public final List<Integer> adbPorts;
        public final int canaryIn;
        public final int canaryLocal;
        public final int launcherUid;
        public final String vpnNet;
        public final List<String> denySrc;

        public Params(FenceMode mode, List<Integer> adbPorts, int canaryIn, int canaryLocal, int launcherUid,
                      String vpnNet, List<String> denySrc) {
            if (mode == null || mode == FenceMode.OFF) {
                throw new IllegalArgumentException("rules are built for watch or on only");
            }
            if (adbPorts == null || adbPorts.isEmpty() || adbPorts.size() > 4) {
                throw new IllegalArgumentException("1 to 4 adbd ports");
            }
            for (int p : adbPorts) {
                checkPort(p);
            }
            checkPort(canaryIn);
            checkPort(canaryLocal);
            if (canaryIn == canaryLocal || adbPorts.contains(canaryIn) || adbPorts.contains(canaryLocal)) {
                throw new IllegalArgumentException("canary ports must differ from each other and from the adbd ports");
            }
            if (launcherUid < 1) {
                throw new IllegalArgumentException("launcher uid");
            }
            if (FenceSettings.normalizeCidr(vpnNet) == null || !vpnNet.equals(FenceSettings.normalizeCidr(vpnNet))) {
                throw new IllegalArgumentException("vpn net must be a normalized CIDR");
            }
            for (String a : denySrc) {
                if (!a.equals(FenceSettings.normalizeAddress(a))) {
                    throw new IllegalArgumentException("deny source must be a dotted IPv4 address");
                }
            }
            this.mode = mode;
            this.adbPorts = new ArrayList<>(adbPorts);
            this.canaryIn = canaryIn;
            this.canaryLocal = canaryLocal;
            this.launcherUid = launcherUid;
            this.vpnNet = vpnNet;
            this.denySrc = new ArrayList<>(denySrc);
        }

        private static void checkPort(int p) {
            if (p < 1 || p > 65535) {
                throw new IllegalArgumentException("port " + p);
            }
        }
    }

    /** Text for {@code iptables-restore -w --noflush}: the two IPv4 chains. */
    public static String restoreV4(Params p) {
        boolean on = p.mode == FenceMode.ON;
        StringBuilder b = new StringBuilder();
        b.append("*filter\n");
        b.append(':').append(CHAIN_IN).append(" - [0:0]\n");
        b.append(':').append(CHAIN_OUT).append(" - [0:0]\n");
        // canary, "v4 in": a connect from the launcher over lo is refused while the INPUT half is loaded
        b.append("-A ").append(CHAIN_IN).append(" -i lo -p tcp --dport ").append(p.canaryIn)
                .append(" -j REJECT --reject-with tcp-reset\n");
        b.append("-A ").append(CHAIN_IN).append(" -i lo -j RETURN\n");
        for (String a : p.denySrc) {
            deny(b, CHAIN_IN, "-s " + a, on);
        }
        b.append("-A ").append(CHAIN_IN).append(" -i tun+ -s ").append(p.vpnNet).append(" -j RETURN\n");
        deny(b, CHAIN_IN, "", on);
        // canary, "v4 local": the launcher uid is refused on this port, where the launcher itself listens
        b.append("-A ").append(CHAIN_OUT).append(" -p tcp --dport ").append(p.canaryLocal)
                .append(" -m owner --uid-owner ").append(p.launcherUid).append(" -j REJECT\n");
        b.append("-A ").append(CHAIN_OUT).append(" -m owner --uid-owner 0 -j RETURN\n");
        b.append("-A ").append(CHAIN_OUT).append(" -m owner --uid-owner 2000 -j RETURN\n");
        b.append("-A ").append(CHAIN_OUT).append(" -m owner --uid-owner ").append(p.launcherUid).append(" -j RETURN\n");
        if (on) {
            b.append("-A ").append(CHAIN_OUT).append(" -j REJECT\n");
        } else {
            b.append("-A ").append(CHAIN_OUT).append(" -m limit --limit 6/min -j LOG --log-uid --log-prefix \"")
                    .append(CHAIN_OUT).append(": \"\n");
            b.append("-A ").append(CHAIN_OUT).append(" -j RETURN\n");
        }
        b.append("COMMIT\n");
        return b.toString();
    }

    /** Text for {@code ip6tables-restore -w --noflush}: all TCP to the adbd ports is dropped, loopback included. */
    public static String restoreV6(Params p) {
        boolean on = p.mode == FenceMode.ON;
        StringBuilder b = new StringBuilder();
        b.append("*filter\n");
        b.append(':').append(CHAIN_IN6).append(" - [0:0]\n");
        // canary, "v6 in" (::1)
        b.append("-A ").append(CHAIN_IN6).append(" -i lo -p tcp --dport ").append(p.canaryIn)
                .append(" -j REJECT --reject-with tcp-reset\n");
        deny(b, CHAIN_IN6, "", on);
        b.append("COMMIT\n");
        return b.toString();
    }

    /** The last or only refusing line of a chain: DROP when enforcing, a rate-limited LOG then RETURN when watching. */
    private static void deny(StringBuilder b, String chain, String match, boolean on) {
        String m = match.isEmpty() ? "" : match + " ";
        if (on) {
            b.append("-A ").append(chain).append(' ').append(m).append("-j DROP\n");
        } else {
            b.append("-A ").append(chain).append(' ').append(m).append("-m limit --limit 6/min -j LOG --log-prefix \"")
                    .append(chain).append(": \"\n");
            b.append("-A ").append(chain).append(' ').append(m).append("-j RETURN\n");
        }
    }

    private static String ports(Params p, int canary) {
        StringBuilder b = new StringBuilder();
        for (int port : p.adbPorts) {
            b.append(port).append(',');
        }
        return b.append(canary).toString();
    }

    private static String jumpIn(Params p, String chain) {
        return "-p tcp -m multiport --dports " + ports(p, p.canaryIn) + " -j " + chain;
    }

    private static String jumpOut(Params p) {
        return "-o lo -p tcp -m multiport --dports " + ports(p, p.canaryLocal) + " -j " + CHAIN_OUT;
    }

    private static void jumpIfMissing(StringBuilder b, String ipt, String hook, String spec) {
        b.append(ipt).append(" -w -C ").append(hook).append(' ').append(spec).append(" 2>/dev/null || ")
                .append(ipt).append(" -w -I ").append(hook).append(" 1 ").append(spec).append('\n');
    }

    /**
     * The whole apply script for {@code sh}: both restore files, then the three jumps, each only if missing.
     * Stops at the first failing step so the exit status says something is wrong.
     */
    public static String applyScript(Params p) {
        StringBuilder b = new StringBuilder();
        b.append("set -e\n");
        b.append("iptables-restore -w --noflush <<'").append(EOF_V4).append("'\n").append(restoreV4(p))
                .append(EOF_V4).append('\n');
        b.append("ip6tables-restore -w --noflush <<'").append(EOF_V6).append("'\n").append(restoreV6(p))
                .append(EOF_V6).append('\n');
        jumpIfMissing(b, "iptables", "INPUT", jumpIn(p, CHAIN_IN));
        jumpIfMissing(b, "iptables", "OUTPUT", jumpOut(p));
        jumpIfMissing(b, "ip6tables", "INPUT", jumpIn(p, CHAIN_IN6));
        return b.toString();
    }

    /**
     * The "remove all" script (for {@code adb_firewall=off}): every jump that points at an own chain is deleted
     * (as often as it is there), then the chains are emptied and deleted. Missing pieces are not errors.
     */
    public static String removeScript() {
        StringBuilder b = new StringBuilder();
        removeChain(b, "iptables", "INPUT", CHAIN_IN);
        removeChain(b, "iptables", "OUTPUT", CHAIN_OUT);
        removeChain(b, "ip6tables", "INPUT", CHAIN_IN6);
        b.append("exit 0\n");
        return b.toString();
    }

    private static void removeChain(StringBuilder b, String ipt, String hook, String chain) {
        // the jump is found by its target, whatever the port list was when it was added
        b.append("while ").append(ipt).append(" -w -S ").append(hook).append(" 2>/dev/null | grep -q -- '-j ")
                .append(chain).append("$'; do\n");
        b.append("  spec=$(").append(ipt).append(" -w -S ").append(hook).append(" | grep -- '-j ").append(chain)
                .append("$' | head -n 1 | sed 's/^-A /-D /')\n");
        b.append("  ").append(ipt).append(" -w $spec || break\n");
        b.append("done\n");
        b.append(ipt).append(" -w -F ").append(chain).append(" 2>/dev/null || true\n");
        b.append(ipt).append(" -w -X ").append(chain).append(" 2>/dev/null || true\n");
    }
}
