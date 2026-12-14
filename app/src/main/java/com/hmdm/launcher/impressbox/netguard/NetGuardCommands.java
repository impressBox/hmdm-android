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

import com.hmdm.launcher.impressbox.ServerSettings;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ProxyInfo;
import android.net.Uri;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import com.fasterxml.jackson.databind.JsonNode;
import com.hmdm.launcher.Const;
import com.hmdm.launcher.helper.SettingsHelper;
import com.hmdm.launcher.impressbox.ElkLog;
import com.hmdm.launcher.impressbox.command.BootInfo;
import com.hmdm.launcher.impressbox.command.BootSnapshot;
import com.hmdm.launcher.impressbox.command.CommandCode;
import com.hmdm.launcher.impressbox.command.CommandEvents;
import com.hmdm.launcher.impressbox.command.CommandOutcome;
import com.hmdm.launcher.impressbox.command.CommandRequest;
import com.hmdm.launcher.impressbox.command.CommandResult;
import com.hmdm.launcher.impressbox.command.EventSink;
import com.hmdm.launcher.impressbox.command.HandlerRegistry;
import com.hmdm.launcher.impressbox.command.PendingStore;
import com.hmdm.launcher.impressbox.shell.AdbException;
import com.hmdm.launcher.impressbox.shell.ShellPrivilege;
import com.hmdm.launcher.impressbox.shell.ShellResult;
import com.hmdm.launcher.json.RemoteLogConfigResponse;
import com.hmdm.launcher.server.ServerService;
import com.hmdm.launcher.server.ServerServiceKeeper;
import com.hmdm.launcher.util.LegacyUtils;
import com.hmdm.launcher.util.Utils;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import retrofit2.Response;

/**
 * Android side of {@code wifiAdd}, {@code setProxy} and {@code setPrivateDns} (docs/launcher-remote-commands.md):
 * thin glue between the arguments, the device-owner calls and {@link NetworkGuard}. The decisions are in
 * {@link NetCommandRules} and {@link NetState}.
 *
 * <p>The guard blocks up to 300 s, so each command runs it on a thread of its own and answers "started" at once; the
 * final result goes out as the result of the same command id through the {@link PendingStore} (as reboot does). After a
 * crash or reboot {@link #recoverAtStart} restores and sends the result of the cut-off command (ROLLED_BACK).</p>
 */
public final class NetGuardCommands {

    static final String AWAIT_GUARD = "netguard";
    private static final long RECORD_WAIT_MS = 10_000;
    private static final long RECOVER_JOIN_MS = 15_000;
    private static final long PROBE_READ_TIMEOUT_MS = 8_000;

    private static NetGuardCommands instance;

    private final Context context;
    private final PendingStore pending;
    private final EventSink sink;
    private final NetworkGuard guard;
    private final EthernetRoutes ethernetRoutes = new EthernetRoutes();

    private NetGuardCommands(Context context, PendingStore pending, EventSink sink) {
        this.context = context;
        this.pending = pending;
        this.sink = sink;
        File file = new File(context.getFilesDir(), "impressbox/netguard/pending.json");
        guard = new NetworkGuard(new GuardStore(file), new AndroidDevice(), new AndroidEvents());
        ethernetRoutes.add(new EthernetShellRoute(NetGuardCommands::runShell, context.getPackageCodePath()));
        VendorEthernetRoutes.addTo(context, ethernetRoutes);
    }

    /** The local adb shell of P3.7 for {@link EthernetShellRoute}. */
    private static EthernetShellRoute.Result runShell(String command, int timeoutMs, int maxOutput) throws Exception {
        NetGuardCommands self;
        synchronized (NetGuardCommands.class) {
            self = instance;
        }
        try {
            ShellResult r = ShellPrivilege.get(self.context).shell().run(command, timeoutMs, maxOutput);
            return new EthernetShellRoute.Result(r.exitCode, r.text());
        } catch (AdbException e) {
            throw new IllegalStateException("local adb shell: " + e.getMessage());
        }
    }

    /**
     * Registers the commands this Android level offers; the others stay UNSUPPORTED (no handler).
     * {@code ethernetSet} is registered only on a device class that {@link EthernetClasses} lists as proven (none yet).
     */
    public static synchronized void register(Context context, HandlerRegistry registry, PendingStore pending,
                                             EventSink sink) {
        instance = new NetGuardCommands(context.getApplicationContext(), pending, sink);
        int sdk = Build.VERSION.SDK_INT;
        if (NetCommandRules.offered(NetState.WIFI, sdk, true)) {
            registry.register(NetState.WIFI, instance::wifiAdd);
        }
        if (NetCommandRules.offered(NetState.PROXY, sdk, true)) {
            registry.register(NetState.PROXY, instance::setProxy);
        }
        if (NetCommandRules.offered(NetState.DNS, sdk, true)) {
            registry.register(NetState.DNS, instance::setPrivateDns);
        }
        if (EthernetClasses.offered(Build.MANUFACTURER, Build.MODEL, sdk)) {
            registry.register(NetState.ETHERNET, instance::ethernetSet);
        }
    }

    /** For getCapabilities: the guarded commands this device offers now (Android level, device owner, Wi-Fi hardware). */
    public static List<String> capabilities(Context context) {
        List<String> out = NetCommandRules.offeredCommands(Build.VERSION.SDK_INT, Utils.isDeviceOwner(context));
        if (!context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI)) {
            out = new ArrayList<>(out);
            out.remove(NetState.WIFI);
        }
        if (EthernetClasses.offered(Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT)) {
            out = new ArrayList<>(out);
            out.add(NetState.ETHERNET);
        }
        return out;
    }

    /**
     * At launcher start: finishes a change a former process left (restore, or resume the wait) and sends the result of
     * the original command id. Waits a short while for a restore so the generic pending resolver does not report
     * that command as lost first. No-op when {@link #register} did not run.
     */
    public static void recoverAtStart() {
        final NetGuardCommands self;
        synchronized (NetGuardCommands.class) {
            self = instance;
        }
        if (self == null) {
            return;
        }
        Thread t = new Thread(self::recover, "impressbox-netguard-recover");
        t.start();
        try {
            t.join(RECOVER_JOIN_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void recover() {
        try {
            NetworkGuard.Outcome o = guard.recover();
            if (o != null) {
                finish(o.cmdId, o.kind, NetCommandRules.toResult(o), null, SystemClock.elapsedRealtime());
            }
        } catch (RuntimeException e) {
            Log.w(Const.LOG_TAG, "NETGUARD: recover failed: " + e);
        }
    }

    // ---- commands

    private CommandOutcome wifiAdd(CommandRequest r) {
        JsonNode a = r.args;
        String ssid = a.path("ssid").asText();
        String security = a.path("security").asText();
        String problem = NetCommandRules.wifiSecurityProblem(security, Build.VERSION.SDK_INT);
        if (problem != null) {
            return done(CommandCode.UNSUPPORTED, problem);
        }
        WifiManager wm = wifi();
        if (wm == null) {
            return done(CommandCode.UNSUPPORTED, "this device has no Wi-Fi");
        }
        if (!wm.isWifiEnabled()) {
            return done(CommandCode.FAILED, "Wi-Fi is switched off");
        }
        if (existing(wm, ssid) != null) {
            return done(CommandCode.REFUSED, "a network with this SSID is already configured");
        }
        final String pass = a.path("passphrase").asText(null);
        final boolean hidden = a.path("hidden").asBoolean(false);
        final boolean connect = a.path("connect").asBoolean(true);
        return guarded(r, new NetworkGuard.Change() {
            @Override
            public String kind() {
                return NetState.WIFI;
            }

            private int prevNetId = -1;
            private String prevSsid;

            @Override
            public String capture() {
                WifiInfo info = wm.getConnectionInfo();
                prevNetId = info == null ? -1 : info.getNetworkId();
                prevSsid = info == null ? null : NetState.cleanSsid(info.getSSID());
                return NetState.wifi(ssid, prevNetId, prevSsid, -1);
            }

            @Override
            public String apply() {
                int id = wm.addNetwork(buildConfig(ssid, security, pass, hidden));
                if (id < 0) {
                    throw new IllegalStateException("addNetwork refused the configuration");
                }
                // from here a restore finds the network by id (or by SSID if the process dies before this is saved)
                String refined = NetState.wifi(ssid, prevNetId, prevSsid, id);
                if (connect && !wm.enableNetwork(id, true)) {
                    throw new IllegalStateException("enableNetwork failed");
                }
                return refined;
            }
        }, a.path("verifySeconds").asInt(0));
    }

    private CommandOutcome setProxy(CommandRequest r) {
        if (ServerSettings.get(context, "proxy") != null) {
            return done(CommandCode.MANAGED_BY_CONFIG, "the HMDM configuration sets a proxy");
        }
        final JsonNode a = r.args;
        return guarded(r, new NetworkGuard.Change() {
            @Override
            public String kind() {
                return NetState.PROXY;
            }

            @Override
            public String capture() {
                return currentProxy();
            }

            @Override
            public String apply() {
                String mode = a.path("mode").asText();
                String excl = null;
                if (a.has("exclusionList")) {
                    StringBuilder sb = new StringBuilder();
                    for (JsonNode n : a.get("exclusionList")) {
                        sb.append(sb.length() == 0 ? "" : ",").append(n.asText());
                    }
                    excl = sb.toString();
                }
                String state = "none".equals(mode) ? NetState.proxy("none", null, 0, null, null)
                        : "pac".equals(mode) ? NetState.proxy("pac", null, 0, null, a.path("pacUrl").asText())
                        : NetState.proxy("manual", a.path("host").asText(), a.path("port").asInt(), excl, null);
                applyProxy(state);
                return null;
            }
        }, a.path("verifySeconds").asInt(0));
    }

    private CommandOutcome setPrivateDns(CommandRequest r) {
        final JsonNode a = r.args;
        final String mode = a.path("mode").asText();
        if ("off".equals(mode) && context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                != PackageManager.PERMISSION_GRANTED) {
            CommandResult need = CommandResult.of(CommandCode.NEEDS_PRIVILEGE,
                    "private DNS off writes a secure setting and needs L1 (WRITE_SECURE_SETTINGS)");
            return CommandOutcome.done(need);
        }
        return guarded(r, new NetworkGuard.Change() {
            @Override
            public String kind() {
                return NetState.DNS;
            }

            @Override
            public String capture() {
                return currentDns();
            }

            @Override
            public String apply() {
                applyDns(NetState.dns(mode, a.path("host").asText(null)));
                return null;
            }
        }, a.path("verifySeconds").asInt(0));
    }

    private CommandOutcome ethernetSet(CommandRequest r) {
        int sdk = Build.VERSION.SDK_INT;
        EthernetClasses.Entry cls = EthernetClasses.find(Build.MANUFACTURER, Build.MODEL, sdk);
        // the level is asked only when the shell route is the one in use (the probe talks to the local adbd)
        com.hmdm.launcher.impressbox.shell.AdbShell.Level level = cls != null && EthernetShellRoute.ID.equals(cls.routeId)
                ? ShellPrivilege.get(context).probe().level
                : com.hmdm.launcher.impressbox.shell.AdbShell.Level.NONE;
        EthernetPlan.Prepared p = EthernetPlan.prepare(r.args, cls, sdk, level, ethernetRoutes);
        if (p.refusal != null) {
            return CommandOutcome.done(p.refusal);
        }
        return guarded(r, p.change, p.verifySeconds);
    }

    // ---- guard on its own thread

    private CommandOutcome guarded(final CommandRequest r, final NetworkGuard.Change change, final int verifySeconds) {
        if (guard.busy()) {
            return done(CommandCode.REFUSED, "another network change is running or unfinished");
        }
        final long startedMs = SystemClock.elapsedRealtime();
        final long deadline = NetCommandRules.pendingDeadlineSeconds(System.currentTimeMillis() / 1000, verifySeconds);
        Thread t = new Thread(() -> {
            // the executor writes the pending record after this handler returns; without it the result cannot be
            // promised, so nothing is applied
            if (!awaitRecord(r.id)) {
                Log.w(Const.LOG_TAG, "NETGUARD: no pending record for " + r.id + ", change not started");
                return;
            }
            NetworkGuard.Outcome o;
            try {
                o = guard.run(r.id, change, verifySeconds);
            } catch (RuntimeException e) {
                CommandResult res = CommandResult.of(CommandCode.FAILED, e.getClass().getSimpleName() + ": " + e.getMessage());
                finish(r.id, r.cmd, res, r, startedMs);
                return;
            }
            finish(r.id, r.cmd, NetCommandRules.toResult(o), r, startedMs);
        }, "impressbox-netguard");
        t.start();
        return CommandOutcome.awaiting(AWAIT_GUARD, deadline);
    }

    private boolean awaitRecord(String id) {
        long until = SystemClock.elapsedRealtime() + RECORD_WAIT_MS;
        while (SystemClock.elapsedRealtime() < until) {
            for (PendingStore.Record rec : pending.all()) {
                if (rec.id.equals(id)) {
                    return true;
                }
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /** Sends the final result of command {@code id} as the pending result and drops its waiting record. */
    private void finish(String id, String cmd, CommandResult result, CommandRequest r, long startedElapsedMs) {
        PendingStore.Record rec = null;
        for (PendingStore.Record p : pending.all()) {
            if (p.id.equals(id)) {
                rec = p;
            }
        }
        if (rec == null) {
            long now = System.currentTimeMillis() / 1000;
            rec = new PendingStore.Record(id, cmd, r == null ? "" : r.actor, AWAIT_GUARD, 0, now, now, -1, 0,
                    r == null ? null : r.caller.label);
        }
        long durationMs = Math.max(0, SystemClock.elapsedRealtime() - startedElapsedMs);
        sink.emit(CommandEvents.pendingResult(rec, result, durationMs));
        pending.remove(id);
    }

    private static CommandOutcome done(CommandCode code, String message) {
        return CommandOutcome.done(CommandResult.of(code, message));
    }

    // ---- Wi-Fi

    private WifiManager wifi() {
        if (!context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI)) {
            return null;
        }
        return (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
    }

    /** The configured network with this SSID, null when none (or the list is hidden from this app). */
    @SuppressWarnings("deprecation")
    private static WifiConfiguration existing(WifiManager wm, String ssid) {
        List<WifiConfiguration> list = wm.getConfiguredNetworks(); // device owner: full list (WifiManager reference)
        if (list == null) {
            return null;
        }
        for (WifiConfiguration c : list) {
            if (NetState.sameSsid(c.SSID, ssid)) {
                return c;
            }
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static WifiConfiguration buildConfig(String ssid, String security, String pass, boolean hidden) {
        WifiConfiguration c = new WifiConfiguration();
        c.SSID = NetState.quoteSsid(ssid);
        c.hiddenSSID = hidden;
        if ("open".equals(security)) {
            c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
        } else if ("wpa2-psk".equals(security)) {
            c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
            c.preSharedKey = "\"" + pass + "\"";
        } else {
            // WPA3-SAE: KeyMgmt.SAE (8) and requirePmf are hidden fields in the legacy configuration on Android 10
            c.allowedKeyManagement.set(8);
            c.preSharedKey = "\"" + pass + "\"";
            c.allowedProtocols.set(WifiConfiguration.Protocol.RSN);
            c.allowedPairwiseCiphers.set(WifiConfiguration.PairwiseCipher.CCMP);
            c.allowedGroupCiphers.set(WifiConfiguration.GroupCipher.CCMP);
            for (String field : new String[] {"requirePmf", "requirePMF"}) {
                try {
                    WifiConfiguration.class.getField(field).setBoolean(c, true);
                    break;
                } catch (Exception e) {
                    // try the other spelling; without it the network may still work on lenient access points
                }
            }
        }
        return c;
    }

    @SuppressWarnings("deprecation")
    private void restoreWifi(String state) {
        JsonNode s = NetState.parse(state);
        WifiManager wm = wifi();
        if (wm == null || !s.has("ssid")) {
            return;
        }
        String ssid = s.path("ssid").asText();
        int prev = s.path("prevNetId").asInt(-1);
        int added = s.path("addedId").asInt(-1);
        // wifiAdd refuses an SSID that exists, so every configuration with this SSID is ours (a crash in addNetwork
        // leaves no addedId: found by SSID)
        List<WifiConfiguration> list = wm.getConfiguredNetworks();
        if (list != null) {
            for (WifiConfiguration c : list) {
                if (NetState.sameSsid(c.SSID, ssid) && c.networkId != prev) {
                    wm.removeNetwork(c.networkId);
                }
            }
        } else if (added >= 0) {
            wm.removeNetwork(added);
        }
        if (prev >= 0) {
            wm.enableNetwork(prev, true);
            wm.reconnect();
        }
        try {
            wm.saveConfiguration();
        } catch (RuntimeException e) {
            // persisted by the system on newer levels
        }
    }

    // ---- proxy

    private String currentProxy() {
        android.content.ContentResolver cr = context.getContentResolver();
        String host = Settings.Global.getString(cr, "global_http_proxy_host");
        String port = Settings.Global.getString(cr, "global_http_proxy_port");
        String excl = Settings.Global.getString(cr, "global_http_proxy_exclusion_list");
        String pac = Settings.Global.getString(cr, "global_proxy_pac_url");
        if ((host == null || host.isEmpty()) && (pac == null || pac.isEmpty())) {
            String plain = Settings.Global.getString(cr, "http_proxy"); // "host:port"
            int colon = plain == null ? -1 : plain.lastIndexOf(':');
            if (colon > 0) {
                host = plain.substring(0, colon);
                port = plain.substring(colon + 1);
            }
        }
        return NetState.proxyFromGlobals(host, port, excl, pac);
    }

    private void applyProxy(String state) {
        JsonNode s = NetState.parse(state);
        DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        ComponentName admin = LegacyUtils.getAdminComponentName(context);
        ProxyInfo info = null;
        String mode = s.path("mode").asText("none");
        if ("manual".equals(mode)) {
            List<String> excl = new ArrayList<>();
            if (s.path("exclusion").isTextual()) {
                for (String e : s.path("exclusion").asText().split(",")) {
                    if (!e.trim().isEmpty()) {
                        excl.add(e.trim());
                    }
                }
            }
            info = ProxyInfo.buildDirectProxy(s.path("host").asText(), s.path("port").asInt(), excl);
        } else if ("pac".equals(mode)) {
            info = ProxyInfo.buildPacProxy(Uri.parse(s.path("pacUrl").asText()));
        }
        dpm.setRecommendedGlobalProxy(admin, info); // null clears; idempotent
    }

    // ---- private DNS

    private String currentDns() {
        android.content.ContentResolver cr = context.getContentResolver();
        return NetState.dnsFromGlobals(Settings.Global.getString(cr, "private_dns_mode"),
                Settings.Global.getString(cr, "private_dns_specifier"));
    }

    private void applyDns(String state) {
        JsonNode s = NetState.parse(state);
        String mode = s.path("mode").asText("opportunistic");
        DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        ComponentName admin = LegacyUtils.getAdminComponentName(context);
        if ("off".equals(mode)) {
            // Android has no device-owner call for off; the setting needs WRITE_SECURE_SETTINGS (L1)
            Settings.Global.putString(context.getContentResolver(), "private_dns_mode", "off");
            return;
        }
        int rc;
        if ("hostname".equals(mode)) {
            rc = dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, s.path("host").asText());
        } else {
            rc = dpm.setGlobalPrivateDnsModeOpportunistic(admin);
        }
        if (rc != DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
            throw new IllegalStateException("the system refused the private DNS setting (code " + rc
                    + (rc == DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING ? ", host not serving DNS-over-TLS" : "")
                    + ")");
        }
    }

    // ---- device and events of the guard

    private final class AndroidDevice implements NetworkGuard.Device {
        @Override
        public void restore(String kind, String previous) throws Exception {
            switch (kind) {
                case NetState.WIFI:
                    restoreWifi(previous);
                    break;
                case NetState.PROXY:
                    applyProxy(previous);
                    break;
                case NetState.DNS:
                    applyDns(previous);
                    break;
                case NetState.ETHERNET:
                    EthernetChange.restore(previous, ethernetRoutes);
                    break;
                default:
                    throw new IllegalArgumentException("unknown kind " + kind);
            }
        }

        /**
         * A cheap authenticated read of HMDM: the device-log rules of this device number (a small GET that changes
         * nothing and consumes no push message), through the launcher's own server client with a short timeout.
         * A 2xx answer that parses is "reachable"; a captive portal's page does not parse.
         */
        @Override
        public boolean hmdmReachable() {
            try {
                SettingsHelper sh = SettingsHelper.getInstance(context);
                if (probe(ServerServiceKeeper.createServerService(sh.getBaseUrl(), PROBE_READ_TIMEOUT_MS), sh)) {
                    return true;
                }
                String second = sh.getSecondaryBaseUrl();
                return second != null && !second.equals(sh.getBaseUrl())
                        && probe(ServerServiceKeeper.createServerService(second, PROBE_READ_TIMEOUT_MS), sh);
            } catch (Exception e) {
                return false;
            }
        }

        private boolean probe(ServerService service, SettingsHelper sh) {
            try {
                Response<RemoteLogConfigResponse> r = service.getRemoteLogConfig(sh.getServerProject(), sh.getDeviceId())
                        .execute();
                return r.isSuccessful() && r.body() != null;
            } catch (Exception e) {
                return false;
            }
        }

        @Override
        public BootSnapshot boot() {
            return BootInfo.now(context);
        }

        @Override
        public long nowMs() {
            return System.currentTimeMillis();
        }

        @Override
        public long elapsedMs() {
            return SystemClock.elapsedRealtime();
        }

        @Override
        public void sleep(long ms) throws InterruptedException {
            Thread.sleep(ms);
        }
    }

    private final class AndroidEvents implements NetworkGuard.Events {
        @Override
        public void emit(String type, String severity, String message, Map<String, Object> payload) {
            Log.i(Const.LOG_TAG, "NETGUARD " + type + ": " + message);
            ElkLog.event(context, type, severity, message, payload);
        }
    }
}
