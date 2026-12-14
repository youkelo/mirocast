package com.youkelo.mirocast.tv;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public class LicenseManager {

    private static final String PREFS = "mirocast_tv_license";
    private static final String KEY_LICENSE = "pro_key";
    private static final String KEY_LAST_IP = "last_phone_ip";
    private static final String MASTER_FAMILY_SEED = "MiroCast-Master-Family-2026-Key";

    public static final int FREE_SESSION_LIMIT_SECONDS = 15 * 60; // 15 minutes

    private final Context context;
    private final SharedPreferences prefs;

    public LicenseManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @SuppressLint("HardwareIds")
    public String getDeviceId() {
        String androidId = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID);
        String raw = (androidId != null && !androidId.isEmpty())
                ? androidId
                : (Build.MANUFACTURER + "-" + Build.MODEL + "-" + Build.DEVICE);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            String hex = toHex(digest).toUpperCase(Locale.US);
            return "MC-" + hex.substring(0, 4) + "-" + hex.substring(4, 8);
        } catch (Exception e) {
            return "MC-0000-0000";
        }
    }

    public String getMasterFamilyKey() {
        String hmac = hmacSha256Hex(MASTER_FAMILY_SEED, BuildConfig.LICENSE_SECRET);
        return "MIRO-FAMILY-" + hmac.substring(0, 4) + "-" + hmac.substring(4, 8);
    }

    public String generateLicenseKey(String deviceId) {
        String normalized = deviceId == null ? "" : deviceId.trim().toUpperCase(Locale.US);
        String hmac = hmacSha256Hex(normalized, BuildConfig.LICENSE_SECRET);
        String sig = hmac.substring(0, 16);
        return "MIRO-" + sig.substring(0, 4) + "-" + sig.substring(4, 8)
                + "-" + sig.substring(8, 12) + "-" + sig.substring(12, 16);
    }

    public boolean verifyLicenseKey(String inputKey) {
        if (inputKey == null) return false;
        String clean = inputKey.trim().toUpperCase(Locale.US);
        if (constantTimeEquals(clean, getMasterFamilyKey())) {
            return true;
        }
        return constantTimeEquals(clean, generateLicenseKey(getDeviceId()));
    }

    public boolean isPro() {
        String saved = prefs.getString(KEY_LICENSE, null);
        return saved != null && verifyLicenseKey(saved);
    }

    public boolean activate(String inputKey) {
        if (!verifyLicenseKey(inputKey)) return false;
        prefs.edit().putString(KEY_LICENSE, inputKey.trim().toUpperCase(Locale.US)).apply();
        return true;
    }

    public String getLastPhoneIp() {
        return prefs.getString(KEY_LAST_IP, "");
    }

    public void setLastPhoneIp(String ip) {
        prefs.edit().putString(KEY_LAST_IP, ip == null ? "" : ip.trim()).apply();
    }

    private static String hmacSha256Hex(String data, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return toHex(raw).toUpperCase(Locale.US);
        } catch (Exception e) {
            return "00000000000000000000000000000000";
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        int res = 0;
        for (int i = 0; i < a.length(); i++) {
            res |= a.charAt(i) ^ b.charAt(i);
        }
        return res == 0;
    }
}
