package com.example.paymentpanel;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Small Android Keystore-backed string store. Plaintext values never enter SharedPreferences. */
final class SecurePreferences {

    static final String FILE_NAME = "secure_store";

    private static final String TAG = "SecurePreferences";
    private static final String KEY_ALIAS = "payment_panel_secure_store_key_v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String VALUE_VERSION = "v1";

    private final SharedPreferences preferences;

    SecurePreferences(Context context) {
        preferences = context.getApplicationContext()
                .getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE);
    }

    synchronized boolean putString(String key, String value) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
            byte[] ciphertext = cipher.doFinal(
                    (value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
            String stored = VALUE_VERSION + ":"
                    + Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + ":"
                    + Base64.encodeToString(ciphertext, Base64.NO_WRAP);
            return preferences.edit().putString(key, stored).commit();
        } catch (Exception e) {
            Log.e(TAG, "Secure value could not be stored: " + e.getClass().getSimpleName());
            return false;
        }
    }

    synchronized String getString(String key) {
        String stored = preferences.getString(key, null);
        if (stored == null || stored.isEmpty()) return null;
        try {
            String[] parts = stored.split(":", 3);
            if (parts.length != 3 || !VALUE_VERSION.equals(parts[0])) return null;
            byte[] iv = Base64.decode(parts[1], Base64.NO_WRAP);
            byte[] ciphertext = Base64.decode(parts[2], Base64.NO_WRAP);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception e) {
            Log.e(TAG, "Secure value could not be read: " + e.getClass().getSimpleName());
            return null;
        }
    }

    synchronized void remove(String... keys) {
        SharedPreferences.Editor editor = preferences.edit();
        for (String key : keys) editor.remove(key);
        editor.apply();
    }

    private SecretKey getOrCreateKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(KEY_ALIAS)) {
            return ((KeyStore.SecretKeyEntry) keyStore.getEntry(KEY_ALIAS, null)).getSecretKey();
        }

        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }
}
