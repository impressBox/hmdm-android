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
import android.net.ConnectivityManager;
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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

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
    private static final long PROBE_READ_TIMEOUT_MS = 8_000;

    private static NetGuardCommands instance;

    private final Context context;
    private final ScheduledExecutorService retries;
    private final PendingStore pending;
    private final EventSink sink;
    private final NetworkGuard guard;
    private final EthernetRoutes ethernetRoutes = new EthernetRoutes();
    /** The start-up recovery; while it runs it owns the commands of a cut-off change (see the hold rule). */
    private final com.hmdm.launcher.impressbox.command.SingleFlight recovery = new com.hmdm.launcher.impressbox.command.SingleFlight();

    private NetGuardCommands(Context context, PendingStore pending, EventSink sink) {
        this.context = context;
        this.pending = pending;
        this.sink = sink;
        File file = storeFile(context);
        // restore retries inside this process (daemon thread: it never keeps the process alive)
        retries = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "impressbox-netguard-retry");
            t.setDaemon(true);
            return t;
        });
        guard = new NetworkGuard(new GuardStore(file), new AndroidDevice(), new AndroidEvents(),
                (delayMs, task) -> retries.schedule(task, delayMs, TimeUnit.MILLISECONDS));
        // while a guard record exists the guard owns the result of its command: the generic resolver must not report it
        pending.setHold(rec -> AWAIT_GUARD.equals(rec.awaiting) && (guard.busy() || recovery.running()));
        ethernetRoutes.add(new EthernetShellRoute(NetGuardCommands::runShell, context.getPackageCodePath()));
        VendorEthernetRoutes.addTo(context, ethernetRoutes);
    }

    /** The pending record of the guard on disk (the ADB keeper reads it to know a restore needs adbd). */
    public static File storeFile(Context context) {
        return new File(context.getFilesDir(), "impressbox/netguard/pending.json");
    }

    /**
     * Builds the guard once for this process (later calls return it). {@link #recoverAtStart} needs only this, not the
     * command runtime: it takes the context, a pending store and an event sink.
     */
    public static synchronized void ensure(Context context, PendingStore pending, EventSink sink) {
        if (instance == null) {
            instance = new NetGuardCommands(context.getApplicationContext(), pending, sink);
        }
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
        ensure(context, pending, sink);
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
     * the original command id, on a thread of its own: this call returns at once. The generic pending resolver does not
     * report that command as lost because the hold rule keeps it away while the guard record exists or this recovery runs.
     * No-op when {@link #register} did not run.
     */
    public static void recoverAtStart() {
        final NetGuardCommands self;
        synchronized (NetGuardCommands.class) {
            self = instance;
        }
        if (self == null) {
            return;
        }
        // Never waits: recovery may wait for Wi-Fi (45 s) and the ADB keeper. The generic resolver is kept away from the
        // guard's commands by the hold rule set in the constructor (guard record on disk, or this recovery still running).
        self.recovery.start(self::recover, "impressbox-netguard-recover");
    }

    private void recover() {
        try {
            if (new GuardStore(storeFile(context)).needsAdb()) {
                // the restore of an Ethernet change goes through the local adbd: make sure the keeper has opened it
                try {
                    com.hmdm.launcher.impressbox.AdbKeeper.ensure(context);
                } catch (RuntimeException e) {
                    Log.w(Const.LOG_TAG, "NETGUARD: ADB check before recovery failed: " + e);
                }
            }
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
        List<WifiConfiguration> configured = configuredList(wm);
        WifiInfo now = wm.getConnectionInfo();
        boolean connected = now != null && (now.getNetworkId() >= 0
                || now.getSupplicantState() == android.net.wifi.SupplicantState.COMPLETED);
        String listProblem = NetCommandRules.wifiListProblem(Build.VERSION.SDK_INT, locationUsable(),
                connected, configured == null ? 0 : configured.size());
        if (listProblem != null) {
            return done(CommandCode.FAILED, listProblem);
        }
        if (existing(configured, ssid) != null) {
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
            public String apply() throws Exception {
                return apply(previous -> {
                });
            }

            @Override
            public String apply(NetworkGuard.Progress progress) throws Exception {
                int id = wm.addNetwork(buildConfig(ssid, security, pass, hidden));
                if (id < 0) {
                    throw new IllegalStateException("addNetwork refused the configuration");
                }
                // the id goes into the pending record before anything else happens to the network, so a restore removes
                // it by id even when the configured-network list cannot be read
                String refined = NetState.wifi(ssid, prevNetId, prevSsid, id);
                try {
                    progress.refine(refined);
                } catch (Exception e) {
                    wm.removeNetwork(id);
                    throw e;
                }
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
        List<String> exclusionItems = new ArrayList<>();
        if (a.has("exclusionList")) {
            for (JsonNode n : a.get("exclusionList")) {
                exclusionItems.add(n.asText());
            }
        }
        String proxyProblem = NetCommandRules.proxyProblem(a.path("mode").asText(), a.path("host").asText(null),
                a.path("port").asInt(0), exclusionItems, a.path("pacUrl").asText(null));
        if (proxyProblem != null) {
            return done(CommandCode.BAD_ARGUMENT, proxyProblem);
        }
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
            public String apply() throws Exception {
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
                verifyProxy(state);
                return null;
            }
        }, a.path("verifySeconds").asInt(0));
    }

    private CommandOutcome setPrivateDns(CommandRequest r) {
        final JsonNode a = r.args;
        final String mode = a.path("mode").asText();
        // "off" is written as a secure setting: needed to set it, and to put it back when the current mode is off
        if (NetCommandRules.dnsNeedsL1(currentDns(), mode) && !canWriteSecure()) {
            CommandResult need = CommandResult.of(CommandCode.NEEDS_PRIVILEGE,
                    "private DNS \"off\" (set now, or to restore after a failed change) writes a secure setting and needs "
                            + "L1 (WRITE_SECURE_SETTINGS)");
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
            public String apply() throws Exception {
                applyDns(NetState.dns(mode, a.path("host").asText(null)), false);
                return null;
            }
        }, a.path("verifySeconds").asInt(0));
    }

    private CommandOutcome ethernetSet(CommandRequest r) {
        int sdk = Build.VERSION.SDK_INT;
        EthernetClasses.Entry cls = EthernetClasses.find(Build.MANUFACTURER, Build.MODEL, sdk);
        // the level is asked only when the shell route is the one in use (the probe talks to the local adbd)
        boolean adbKeep = com.hmdm.launcher.impressbox.AdbPolicy.parseMode(
                ServerSettings.get(context, com.hmdm.launcher.impressbox.AdbPolicy.SETTING_MODE))
                == com.hmdm.launcher.impressbox.AdbPolicy.Mode.KEEP;
        com.hmdm.launcher.impressbox.shell.AdbShell.Level level = cls != null && adbKeep
                && EthernetShellRoute.ID.equals(cls.routeId)
                ? ShellPrivilege.get(context).probe().level
                : com.hmdm.launcher.impressbox.shell.AdbShell.Level.NONE;
        EthernetPlan.Prepared p = EthernetPlan.prepare(r.args, cls, sdk, level, ethernetRoutes, adbKeep,
                this::ethernetAddresses, LINK_CLOCK);
        if (p.refusal != null) {
            return CommandOutcome.done(p.refusal);
        }
        return guarded(r, p.change, p.verifySeconds);
    }

    private static final EthernetLinkWait.Clock LINK_CLOCK = new EthernetLinkWait.Clock() {
        @Override
        public long nowMs() {
            return SystemClock.elapsedRealtime();
        }

        @Override
        public void sleep(long ms) throws InterruptedException {
            Thread.sleep(ms);
        }
    };

    /** The IPv4 addresses the Ethernet network of {@code iface} has now (its live LinkProperties). */
    @SuppressWarnings("deprecation")
    private List<String> ethernetAddresses(String iface) {
        List<String> out = new ArrayList<>();
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return out;
        }
        for (android.net.Network n : cm.getAllNetworks()) {
            android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            android.net.LinkProperties lp = cm.getLinkProperties(n);
            if (caps == null || lp == null || !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
                    || (lp.getInterfaceName() != null && !lp.getInterfaceName().equals(iface))) {
                continue;
            }
            for (android.net.LinkAddress a : lp.getLinkAddresses()) {
                if (a.getAddress() instanceof java.net.Inet4Address) {
                    out.add(a.getAddress().getHostAddress());
                }
            }
        }
        return out;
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

    @SuppressWarnings("deprecation")
    private static List<WifiConfiguration> configuredList(WifiManager wm) {
        return wm.getConfiguredNetworks(); // device owner: full list (WifiManager reference)
    }

    /** The configured network with this SSID, null when none. */
    @SuppressWarnings("deprecation")
    private static WifiConfiguration existing(List<WifiConfiguration> list, String ssid) {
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
        List<WifiConfiguration> list = configuredList(wm);
        List<WifiRestoreRules.Net> nets = null;
        if (list != null) {
            nets = new ArrayList<>();
            for (WifiConfiguration c : list) {
                nets.add(new WifiRestoreRules.Net(c.networkId, c.SSID));
            }
        }
        WifiRestoreRules.Plan plan = WifiRestoreRules.plan(state, nets,
                NetCommandRules.emptyWifiListTrusted(Build.VERSION.SDK_INT, wm.isWifiEnabled(), locationUsable()));
        if (plan.problem != null) {
            throw new IllegalStateException(plan.problem);
        }
        for (int id : plan.remove) {
            if (!wm.removeNetwork(id)) {
                // false is accepted only when a non-empty readable list does not hold the id (gone already)
                if (!WifiRestoreRules.removalRefusalAcceptable(plan.listUnknown, id, currentNets(wm))) {
                    throw new IllegalStateException("removeNetwork " + id + " did not succeed");
                }
            }
        }
        if (plan.enable >= 0) {
            if (!wm.enableNetwork(plan.enable, true)) {
                throw new IllegalStateException("enableNetwork of the previous network failed");
            }
            if (!wm.reconnect()) {
                throw new IllegalStateException("reconnect failed");
            }
        }
        try {
            wm.saveConfiguration(); // a no-op returning false on newer levels: the system persists by itself
        } catch (RuntimeException e) {
            // persisted by the system on newer levels
        }
    }

    /** The configured networks as the restore rules see them, null when the call failed. */
    @SuppressWarnings("deprecation")
    private static List<WifiRestoreRules.Net> currentNets(WifiManager wm) {
        List<WifiConfiguration> list = wm.getConfiguredNetworks();
        if (list == null) {
            return null;
        }
        List<WifiRestoreRules.Net> nets = new ArrayList<>();
        for (WifiConfiguration c : list) {
            nets.add(new WifiRestoreRules.Net(c.networkId, c.SSID));
        }
        return nets;
    }

    /** Location mode on and the permission the Wi-Fi list needs granted (the list is hidden from the app otherwise). */
    private boolean locationUsable() {
        try {
            boolean on;
            if (Build.VERSION.SDK_INT >= 28) {
                android.location.LocationManager lm = (android.location.LocationManager) context
                        .getSystemService(Context.LOCATION_SERVICE);
                on = lm != null && lm.isLocationEnabled();
            } else {
                on = Settings.Secure.getInt(context.getContentResolver(), Settings.Secure.LOCATION_MODE,
                        Settings.Secure.LOCATION_MODE_OFF) != Settings.Secure.LOCATION_MODE_OFF;
            }
            return on && (Build.VERSION.SDK_INT < 23 || context.checkSelfPermission(
                    android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean canWriteSecure() {
        return context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                == PackageManager.PERMISSION_GRANTED;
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

    /** The system must report the proxy that was set: an invalid one is dropped silently by Android. */
    private void verifyProxy(String wanted) throws InterruptedException {
        if ("none".equals(NetState.parse(wanted).path("mode").asText("none"))) {
            return; // clearing is always valid; the network may bring a proxy of its own, so there is nothing to compare
        }
        String actual;
        for (int i = 0; i < 4; i++) {
            actual = reportedProxy();
            if (NetState.proxyMatches(wanted, actual)) {
                return;
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException("the system does not report the proxy that was set");
    }

    /** The global proxy as {@link ConnectivityManager#getDefaultProxy} reports it, as a state text. */
    private String reportedProxy() {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        ProxyInfo p = cm == null ? null : cm.getDefaultProxy();
        if (p == null) {
            return NetState.proxy("none", null, 0, null, null);
        }
        Uri pac = p.getPacFileUrl();
        if (pac != null && !Uri.EMPTY.equals(pac)) {
            return NetState.proxy("pac", null, 0, null, pac.toString());
        }
        String host = p.getHost();
        if (host == null || host.isEmpty()) {
            return NetState.proxy("none", null, 0, null, null);
        }
        StringBuilder excl = new StringBuilder();
        String[] list = p.getExclusionList();
        if (list != null) {
            for (String e : list) {
                excl.append(excl.length() == 0 ? "" : ",").append(e);
            }
        }
        return NetState.proxy("manual", host, p.getPort(), excl.toString(), null);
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

    private void applyDns(String state, boolean restoring) throws Exception {
        JsonNode s = NetState.parse(state);
        String mode = s.path("mode").asText("opportunistic");
        DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        ComponentName admin = LegacyUtils.getAdminComponentName(context);
        if ("off".equals(mode)) {
            // Android has no device-owner call for off; the setting needs WRITE_SECURE_SETTINGS (L1)
            if (!canWriteSecure()) {
                throw new NetworkGuard.RestoreBlockedException("private DNS off needs WRITE_SECURE_SETTINGS (L1)");
            }
            Settings.Global.putString(context.getContentResolver(), "private_dns_mode", "off");
            return;
        }
        int rc;
        if ("hostname".equals(mode)) {
            rc = dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, s.path("host").asText());
        } else {
            rc = dpm.setGlobalPrivateDnsModeOpportunistic(admin);
        }
        if (restoring && DnsRestoreRules.fallBackToOpportunistic(mode,
                rc == DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING)) {
            // the old hostname is refused while the failed private DNS is current: put the unchecked mode back so the
            // box has working DNS, say so, and try the hostname again later
            if (dpm.setGlobalPrivateDnsModeOpportunistic(admin) != DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
                throw new IllegalStateException("the system refused opportunistic private DNS after the host check failed");
            }
            String host = s.path("host").asText();
            Map<String, Object> p = new java.util.LinkedHashMap<>();
            p.put("host", host);
            ElkLog.event(context, "launcher.net.dns.restoredOpportunistic", "warn",
                    "private DNS restored to opportunistic: the old hostname is not serving yet", p);
            scheduleDnsHostRetry(admin, host, 0);
            return;
        }
        if (rc != DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
            throw new IllegalStateException("the system refused the private DNS setting (code " + rc
                    + (rc == DevicePolicyManager.PRIVATE_DNS_SET_ERROR_HOST_NOT_SERVING ? ", host not serving DNS-over-TLS" : "")
                    + ")");
        }
    }

    /** Tries the hostname again later (in-process; a restart of the launcher ends the tries and leaves opportunistic). */
    private void scheduleDnsHostRetry(final ComponentName admin, final String host, final int n) {
        long delay = DnsRestoreRules.hostRetryDelayMs(n);
        if (delay < 0) {
            return;
        }
        try {
            retries.schedule(() -> {
                try {
                    if (!DnsRestoreRules.retryStillWanted(NetState.parse(currentDns()).path("mode").asText(""))) {
                        return; // somebody changed the mode since
                    }
                    DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
                    int rc = dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, host);
                    if (rc == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) {
                        Map<String, Object> p = new java.util.LinkedHashMap<>();
                        p.put("host", host);
                        ElkLog.event(context, "launcher.net.dns.hostnameRestored", "info",
                                "private DNS hostname put back after the fallback to opportunistic", p);
                    } else {
                        scheduleDnsHostRetry(admin, host, n + 1);
                    }
                } catch (RuntimeException e) {
                    scheduleDnsHostRetry(admin, host, n + 1);
                }
            }, delay, TimeUnit.MILLISECONDS);
        } catch (RuntimeException e) {
            // the executor is gone: stay on opportunistic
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
                    applyDns(previous, true);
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

        /** Wi-Fi restore after a boot: wait (at most 45 s) until Wi-Fi is on and its configured list is readable. */
        @Override
        public void awaitReady(String kind) throws InterruptedException {
            if (!NetState.WIFI.equals(kind)) {
                return;
            }
            WifiManager wm = wifi();
            long until = SystemClock.elapsedRealtime() + 45_000;
            while (wm != null && SystemClock.elapsedRealtime() < until) {
                @SuppressWarnings("deprecation")
                List<WifiConfiguration> list = wm.isWifiEnabled() ? wm.getConfiguredNetworks() : null;
                if (list != null && !list.isEmpty()) {
                    return;
                }
                Thread.sleep(2_000);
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
