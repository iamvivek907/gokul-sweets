package in.gokulsweets.mobile.core;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Persists one approved credential encrypted with an app-private Android Keystore key. */
public final class DeviceCredential {
    private static final String ALIAS = "gokul-native-device-v1";
    private static final Object LOCK = new Object();
    private final android.content.SharedPreferences store;

    public DeviceCredential(Context context) {
        store = context.getSharedPreferences("gokul-protected-device", Context.MODE_PRIVATE);
    }

    /** Reads the currently signed-in device, clearing unusable ciphertext. */
    public String read() {
        synchronized (LOCK) {
            String saved = store.getString("device", "");
            if (saved.isEmpty()) return "";
            try {
                byte[] value = Base64.decode(saved, Base64.NO_WRAP);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, value, 0, 12));
                return new String(cipher.doFinal(value, 12, value.length - 12), StandardCharsets.US_ASCII);
            } catch (Exception unavailable) {
                clear();
                return "";
            }
        }
    }

    /** Updates protected storage after successful server verification. */
    public void save(String token) {
        synchronized (LOCK) {
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key());
                byte[] body = cipher.doFinal(token.getBytes(StandardCharsets.US_ASCII));
                byte[] iv = cipher.getIV();
                byte[] value = Arrays.copyOf(iv, iv.length + body.length);
                System.arraycopy(body, 0, value, iv.length, body.length);
                store.edit().putString("device", Base64.encodeToString(value, Base64.NO_WRAP)).apply();
            } catch (Exception unavailable) {
                clear();
            }
        }
    }

    /** Stable random key for retrying an approval on its original installation. */
    public String installationId() {
        synchronized (LOCK) {
            String installation = store.getString("installation", "");
            if (!installation.isEmpty()) return installation;
            installation = java.util.UUID.randomUUID().toString();
            if (!store.edit().putString("installation", installation).commit()) {
                throw new IllegalStateException("Could not store the installation identity");
            }
            return installation;
        }
    }

    /** Removes the locally usable credential. */
    public void clear() {
        synchronized (LOCK) {
            store.edit().remove("device").apply();
        }
    }

    private SecretKey key() throws Exception {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        var previous = keys.getKey(ALIAS, null);
        if (previous instanceof SecretKey) return (SecretKey) previous;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
}
