package com.yisheng.sub;

import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import java.nio.charset.StandardCharsets;

final class TranslationSettings {
    private static final String ALIAS = "yisheng.translation";
    private static final String PAYLOAD = "credentials_v1";

    static synchronized String[] read(SharedPreferences prefs) throws Exception {
        String stored = prefs.getString(PAYLOAD, null);
        if (stored == null) {
            String id = prefs.getString("baidu_appid", "");
            String secret = prefs.getString("baidu_secret", "");
            if (prefs.contains("baidu_appid") || prefs.contains("baidu_secret")) {
                save(prefs, id, secret, prefs.getBoolean("baidu_advanced", false));
            }
            return new String[]{id, secret};
        }
        JSONArray envelope = new JSONArray(stored);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128,
                Base64.decode(envelope.getString(0), Base64.NO_WRAP)));
        byte[] clear = cipher.doFinal(Base64.decode(envelope.getString(1), Base64.NO_WRAP));
        JSONArray pair = new JSONArray(new String(clear, StandardCharsets.UTF_8));
        return new String[]{pair.getString(0), pair.getString(1)};
    }

    static synchronized void save(SharedPreferences prefs, String id, String secret, boolean advanced)
            throws Exception {
        SharedPreferences.Editor editor = prefs.edit().remove("baidu_appid").remove("baidu_secret")
                .putBoolean("baidu_advanced", advanced);
        if (id.isEmpty() && secret.isEmpty()) {
            editor.remove(PAYLOAD);
        } else {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(true));
            byte[] clear = new JSONArray().put(id).put(secret).toString().getBytes(StandardCharsets.UTF_8);
            editor.putString(PAYLOAD, new JSONArray()
                    .put(Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP))
                    .put(Base64.encodeToString(cipher.doFinal(clear), Base64.NO_WRAP)).toString());
        }
        if (!editor.commit()) throw new IOException("Cannot persist translation settings");
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey key = (SecretKey) store.getKey(ALIAS, null);
        if (key != null) return key;
        if (!create) throw new GeneralSecurityException("Translation key unavailable");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
}
