package com.zhijie.aiquota;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Local storage. Tokens are AES-GCM encrypted with an AndroidKeyStore key; never leave the phone. */
final class Store {
    private static final String PREFS = "aiquota";
    private static final String ALIAS = "aiquota_token_key";

    private Store() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- tokens (encrypted) ----
    static void saveTokens(Context c, String access, String refresh, String accountId,
                           String email, String plan) {
        SharedPreferences.Editor e = prefs(c).edit();
        e.putString("access", encrypt(access));
        e.putString("refresh", encrypt(refresh));
        e.putString("account_id", accountId == null ? "" : accountId);
        e.putString("email", email == null ? "" : email);
        e.putString("plan", plan == null ? "" : plan);
        e.putLong("last_refresh", System.currentTimeMillis());
        e.apply();
    }

    static String accessToken(Context c) { return decrypt(prefs(c).getString("access", null)); }
    static String refreshToken(Context c) { return decrypt(prefs(c).getString("refresh", null)); }
    static String accountId(Context c) { return prefs(c).getString("account_id", ""); }
    static String email(Context c) { return prefs(c).getString("email", ""); }
    static String plan(Context c) { return prefs(c).getString("plan", ""); }
    static long lastRefresh(Context c) { return prefs(c).getLong("last_refresh", 0); }
    static boolean isLoggedIn(Context c) {
        String a = accessToken(c);
        return a != null && !a.isEmpty();
    }

    static void clearTokens(Context c) {
        prefs(c).edit()
                .remove("access").remove("refresh").remove("account_id")
                .remove("email").remove("plan").remove("last_refresh")
                .apply();
    }

    // ---- usage snapshot (plain JSON, no secrets) ----
    static void saveSnapshot(Context c, JSONObject snap) {
        prefs(c).edit().putString("snapshot", snap.toString()).apply();
    }

    static JSONObject snapshot(Context c) {
        String s = prefs(c).getString("snapshot", null);
        if (s == null) return null;
        try { return new JSONObject(s); } catch (Exception e) { return null; }
    }

    static void clearSnapshot(Context c) {
        prefs(c).edit().remove("snapshot").apply();
    }

    /** Bottleneck percentage shown on the floating ball: the smaller remaining window. -1 if unknown. */
    static int bottleneckLeft(JSONObject snap) {
        if (snap == null) return -1;
        try {
            org.json.JSONArray w = snap.optJSONArray("windows");
            if (w == null || w.length() == 0) return -1;
            int min = 100;
            for (int i = 0; i < w.length(); i++) {
                int left = w.getJSONObject(i).optInt("left", 100);
                if (left < min) min = left;
            }
            return Math.max(0, Math.min(100, min));
        } catch (Exception e) { return -1; }
    }

    // ---- crypto ----
    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) {
            return ((KeyStore.SecretKeyEntry) ks.getEntry(ALIAS, null)).getSecretKey();
        }
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return gen.generateKey();
    }

    private static String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = cipher.getIV();
            byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return Base64.encodeToString(out, Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    private static String decrypt(String stored) {
        if (stored == null || stored.isEmpty()) return null;
        try {
            byte[] raw = Base64.decode(stored, Base64.NO_WRAP);
            byte[] iv = new byte[12];
            System.arraycopy(raw, 0, iv, 0, 12);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            byte[] pt = cipher.doFinal(raw, 12, raw.length - 12);
            return new String(pt, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }
}
