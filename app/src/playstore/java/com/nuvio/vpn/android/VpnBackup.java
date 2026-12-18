package com.nuvio.vpn.android;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
/** Keep encrypted local comparison caches compatible across upgrades. No profile exports. */
public final class VpnBackup {
    public static final String KEY = "vpn_profiles_v1";
    public static String prepareExport(Context context, String previous) { return ""; }
    public static void restoreSetup(Context context, String data) {}
    public static String sealCache(String json) throws Exception {
        try { return sealCache(json, null); }
        catch (Exception invalid) { throw new IOException("Local backup settings could not be protected."); }
    }
    static String sealCache(String json, SecretKey testKey) throws Exception {
        JSONObject data = new JSONObject(json);
        boolean changed = false;
        for (Iterator<String> keys = data.keys(); keys.hasNext();) {
            String name = keys.next();
            if (!protectedCacheKey(name)) continue;
            byte[] plain = data.getJSONObject(name).toString().getBytes(StandardCharsets.UTF_8);
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, testKey == null ? cacheKey() : testKey);
                cipher.updateAAD(name.getBytes(StandardCharsets.US_ASCII));
                data.put(name, new JSONObject().put("localEncrypted", Base64.encodeToString(cipher.doFinal(plain), Base64.NO_WRAP))
                        .put("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)));
                changed = true;
            } finally { Arrays.fill(plain, (byte) 0); }
        }
        return changed ? data.toString() : json;
    }
    public static String openCache(String json) throws Exception {
        try { return openCache(json, null); }
        catch (Exception invalid) { throw new IOException("Local backup settings could not be opened."); }
    }
    static String openCache(String json, SecretKey testKey) throws Exception {
        JSONObject data = new JSONObject(json);
        boolean changed = false;
        for (Iterator<String> keys = data.keys(); keys.hasNext();) {
            String name = keys.next();
            if (!protectedCacheKey(name)) continue;
            JSONObject entry = data.getJSONObject(name);
            if (!entry.has("localEncrypted")) {
                if (!"str".equals(entry.optString("t")) || !(entry.opt("v") instanceof String))
                    throw new IOException("Invalid protected backup entry.");
                continue;
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, testKey == null ? cacheKey() : testKey,
                    new GCMParameterSpec(128, Base64.decode(entry.getString("iv"), Base64.NO_WRAP)));
            cipher.updateAAD(name.getBytes(StandardCharsets.US_ASCII));
            byte[] plain = cipher.doFinal(Base64.decode(entry.getString("localEncrypted"), Base64.NO_WRAP));
            try { data.put(name, new JSONObject(new String(plain, StandardCharsets.UTF_8))); changed = true; }
            finally { Arrays.fill(plain, (byte) 0); }
        }
        return changed ? data.toString() : json;
    }
    private static boolean protectedCacheKey(String name) {
        return KEY.equals(name) || name.matches("usenet_sources_v1_p[1-9][0-9]*");
    }
    private static synchronized SecretKey cacheKey() throws Exception {
        String alias = "nuvio.vpn.backup-cache.v1";
        KeyStore store = KeyStore.getInstance("AndroidKeyStore"); store.load(null);
        SecretKey key = (SecretKey) store.getKey(alias, null);
        if (key != null) return key;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
}
