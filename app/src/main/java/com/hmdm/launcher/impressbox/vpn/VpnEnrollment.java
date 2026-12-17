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

package com.hmdm.launcher.impressbox.vpn;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import com.hmdm.launcher.BuildConfig;
import com.hmdm.launcher.Const;
import com.hmdm.launcher.util.RemoteLogger;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Self-enrollment with the hub's registrar (k8s-services vpn/registrar): the device sends its device ID and
 * WireGuard public key, signed with HMAC-SHA256(VPN_REGISTER_SECRET, deviceId + "\n" + publicKey + "\n" + ts),
 * and gets back its tunnel address, the hub endpoint and the hub key.
 *
 * The answer is cached (VpnFiles registration.json) and used as long as the registrar cannot be reached, so
 * a device that enrolled once keeps its tunnel through registrar or network outages. It is re-confirmed
 * every RECONFIRM_MS, when the key changed, or when the caller says the hub stopped answering.
 * Runs on the VpnKeeper thread (blocking network I/O).
 */
public final class VpnEnrollment {

    // Timing and the 403/409 back-off: VpnEnrollmentRules
    private static final int TIMEOUT_MS = 15000;

    private static long lastAttempt;
    private static String lastLogged;

    private VpnEnrollment() {}

    public static final class Result {
        public String address;
        public String endpoint;
        public String serverKey;
        public String allowedIps;
        public String problem;
        // impressBox P2.1: what happened in this call, for the launcher.vpn.enrolled event
        /** A registrar request was made in this call. */
        public boolean attempted;
        public boolean attemptOk;
        /** The registrar's HTTP status; 0 when there was none. */
        public int httpStatus;
        public String attemptReason;
    }

    private static final class RegistrarException extends Exception {
        final int httpStatus;

        RegistrarException(int httpStatus, String message) {
            super(message);
            this.httpStatus = httpStatus;
        }
    }

    public static boolean isAvailable() {
        return !TextUtils.isEmpty(BuildConfig.VPN_REGISTER_URL) && !TextUtils.isEmpty(BuildConfig.VPN_REGISTER_SECRET);
    }

    public static synchronized Result get(Context context, String deviceId, String publicKey, boolean hubLost) {
        Result result = new Result();
        JSONObject cached = VpnFiles.readRegistration(context);
        VpnEnrollmentRules.Cached cachedRules = null;
        if (cached != null) {
            cachedRules = new VpnEnrollmentRules.Cached();
            cachedRules.deviceId = cached.optString("device_id");
            cachedRules.publicKey = cached.optString("public_key");
            cachedRules.address = cached.optString("address");
            cachedRules.timeMs = cached.optLong("time", 0);
        }
        VpnEnrollmentRules.Refusals refusals = readRefusals(context);
        long now = System.currentTimeMillis();
        // Rules (VpnEnrollmentRules): a cached tunnel for this key is kept even when only the number changed;
        // 403/409 back off 30 min, 1 h, 2 h ... 12 h
        VpnEnrollmentRules.Decision decision = VpnEnrollmentRules.decide(now, deviceId, publicKey, cachedRules,
                hubLost, lastAttempt, refusals);
        boolean usable = decision.useCached;
        boolean renamed = decision.kind == VpnEnrollmentRules.Kind.RENAMED;

        if (TextUtils.isEmpty(deviceId)) {
            result.problem = "no device ID yet, cannot enroll";
        } else if (decision.attempt) {
            lastAttempt = now;
            try {
                result.attempted = true;
                JSONObject answer = register(deviceId, publicKey);
                result.attemptOk = true;
                result.httpStatus = 200;
                answer.put("public_key", publicKey);
                answer.put("device_id", deviceId);
                answer.put("time", System.currentTimeMillis());
                VpnFiles.writeRegistration(context, answer);
                VpnFiles.writeRefusals(context, null);
                String message = "VPN: enrolled with the hub as " + answer.optString("address")
                        + (renamed ? " under the new number" : "");
                if (!usable || renamed || !answer.optString("address").equals(cached.optString("address"))) {
                    RemoteLogger.log(context, Const.LOG_INFO, message);
                }
                cached = answer;
                usable = true;
                lastLogged = null;
            } catch (Exception e) {
                result.attemptOk = false;
                result.attemptReason = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                if (e instanceof RegistrarException) {
                    result.httpStatus = ((RegistrarException) e).httpStatus;
                }
                VpnEnrollmentRules.Refusals after = VpnEnrollmentRules.afterFailure(refusals, deviceId, publicKey,
                        result.httpStatus, System.currentTimeMillis());
                if (after != refusals) {
                    VpnFiles.writeRefusals(context, after);
                }
                // The cached registration is never removed by a failure, a refusal included
                String message = "VPN: enrollment failed: " + e.getMessage()
                        + (usable ? " (keeping the tunnel from the last enrollment)" : "");
                if (!message.equals(lastLogged)) {
                    RemoteLogger.log(context, Const.LOG_WARN, message);
                    lastLogged = message;
                }
                if (!usable) {
                    result.problem = "not enrolled yet: " + e.getMessage();
                }
            }
        }
        if (usable) {
            result.address = cached.optString("address");
            result.endpoint = cached.optString("endpoint");
            result.serverKey = cached.optString("server_key");
            result.allowedIps = cached.optString("allowed_ips", null);
        }
        return result;
    }

    private static VpnEnrollmentRules.Refusals readRefusals(Context context) {
        JSONObject o = VpnFiles.readRefusals(context);
        if (o == null || o.optInt("count", 0) <= 0) {
            return null;
        }
        VpnEnrollmentRules.Refusals r = new VpnEnrollmentRules.Refusals();
        r.count = o.optInt("count");
        r.lastMs = o.optLong("time", 0);
        r.status = o.optInt("status", 0);
        r.deviceId = o.optString("device_id");
        r.publicKey = o.optString("public_key");
        return r;
    }

    private static JSONObject register(String deviceId, String publicKey) throws Exception {
        long ts = System.currentTimeMillis() / 1000;
        JSONObject body = new JSONObject();
        body.put("device_id", deviceId);
        body.put("public_key", publicKey);
        body.put("ts", ts);
        body.put("sig", hmacSha256Hex(BuildConfig.VPN_REGISTER_SECRET, deviceId + "\n" + publicKey + "\n" + ts));
        byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);

        HttpURLConnection connection = (HttpURLConnection) new URL(BuildConfig.VPN_REGISTER_URL).openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setFixedLengthStreamingMode(data.length);
            OutputStream out = connection.getOutputStream();
            out.write(data);
            out.close();
            int code = connection.getResponseCode();
            InputStream in = code < 400 ? connection.getInputStream() : connection.getErrorStream();
            String text = in != null ? readAll(in) : "";
            JSONObject answer = text.isEmpty() ? new JSONObject() : new JSONObject(text);
            if (code != 200) {
                throw new RegistrarException(code, "HTTP " + code + " " + answer.optString("error"));
            }
            for (String key : new String[]{"address", "endpoint", "server_key"}) {
                if (TextUtils.isEmpty(answer.optString(key))) {
                    throw new RegistrarException(200, "incomplete answer from the registrar (" + key + ")");
                }
            }
            return answer;
        } finally {
            connection.disconnect();
        }
    }

    private static String hmacSha256Hex(String secret, String message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int n;
        while ((n = in.read(chunk)) > 0 && buffer.size() < 65536) {
            buffer.write(chunk, 0, n);
        }
        in.close();
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }
}
