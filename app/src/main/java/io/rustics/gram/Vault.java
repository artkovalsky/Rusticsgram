package io.rustics.gram;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Keystore operations and synchronous first-creation writes run on the transport thread. */
final class Vault {
    private static final String ALIAS = "rustics.v1";
    private final Context app;
    private final SharedPreferences prefs;
    private final SecretKey key;

    Vault(Context app, SharedPreferences prefs) throws Exception {
        this(app,prefs,masterKey());
    }

    Vault(Context app, SharedPreferences prefs, SecretKey key) {
        this.app = app;
        this.prefs = prefs;
        this.key = key;
    }

    private static SecretKey masterKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
            gen.generateKey();
        }
        return (SecretKey) store.getKey(ALIAS, null);
    }

    // Called on the transport thread, with the slot that produced the event.
    // Closing a client during a profile switch does not sign it out.
    void rememberIdentity(int slot,JSONObject event) throws Exception {
        String name="qr.user."+slot;
        if("me".equals(event.optString("event"))){
            long id=event.optLong("id");
            if(id>0 && id<(1L<<53))save(name,Long.toString(id));
        }else if("auth".equals(event.optString("event"))){
            String stage=event.optString("stage");
            if("WaitPhoneNumber".equals(stage) || "LoggingOut".equals(stage)){
                // Empty means TDLib positively reported an unused slot.
                prefs.edit().putString(name,"").apply();
            }else if("Ready".equals(stage) && "".equals(prefs.getString(name,null))){
                prefs.edit().remove(name).apply();
            }
        }
    }

    JSONArray otherUsers(int slot) throws Exception {
        JSONArray ids=new JSONArray();
        for(int other=1;other<=3;other++){
            if(other==slot)continue;
            String name="qr.user."+other;
            if(!prefs.contains(name)){
                // Older versions created encrypted databases without this index.
                // Do not request a QR token with an incomplete exclusion list.
                if(prefs.contains("db."+other))throw new IllegalStateException();
                continue;
            }
            if(prefs.getString(name,"").isEmpty())continue;
            long id=Long.parseLong(read(name));
            if(id<=0 || id>=(1L<<53))throw new IllegalStateException();
            ids.put(id);
        }
        return ids;
    }

    private static String encode(byte[] bytes) { return Base64.encodeToString(bytes, Base64.NO_WRAP); }
    private void save(String name, String value) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        String record = encode(cipher.getIV()) + "." + encode(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        if (!prefs.edit().putString(name, record).commit()) throw new java.io.IOException();
    }

    private String read(String name) throws Exception {
        String record = prefs.getString(name, "");
        int dot = record.indexOf('.');
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128,
                Base64.decode(record.substring(0, dot), Base64.NO_WRAP)));
        cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        return new String(cipher.doFinal(Base64.decode(record.substring(dot + 1), Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }

    JSONObject account(int slot) throws Exception {
        // Keep a previously configured installation working across an in-place upgrade.
        JSONObject api = BuildConfig.SAMPLE_API && prefs.contains("api") ? new JSONObject(read("api"))
                : Native.obj("api", BuildConfig.TELEGRAM_API_ID, "hash", BuildConfig.TELEGRAM_API_HASH);
        return session(slot, api);
    }

    JSONObject session(int slot, JSONObject credentials) throws Exception {
        String name = "db." + slot;
        if (!prefs.contains(name)) {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            save(name, encode(bytes));
        }
        File dir = new File(app.getNoBackupFilesDir(), "account-" + slot);
        return new JSONObject(credentials.toString()).put("cmd", "start").put("key", read(name))
                .put("dir", dir.getAbsolutePath()).put("lang", Locale.getDefault().getLanguage())
                .put("model", Build.MODEL).put("system", "Android " + Build.VERSION.RELEASE);
    }
}
