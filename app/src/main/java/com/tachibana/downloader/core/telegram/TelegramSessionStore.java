/*
 * Copyright (C) 2026 Download Navi contributors
 *
 * This file is part of Download Navi.
 *
 * Download Navi is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package com.tachibana.downloader.core.telegram;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.security.KeyStore;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/*
 * Stores Telegram application credentials and the TDLib database key.
 * The database key is wrapped with Android Keystore when available; on API 21-22
 * it is kept in private preferences because Keystore AES/GCM is not available.
 */
public class TelegramSessionStore
{
    private static final String PREFS = "telegram_session";
    private static final String KEY_API_ID = "api_id";
    private static final String KEY_API_HASH = "api_hash";
    private static final String KEY_DB_KEY = "db_key";
    private static final String KEY_ALIAS = "download_navi_telegram_db";

    private final Context appContext;
    private final SharedPreferences prefs;

    public TelegramSessionStore(@NonNull Context context)
    {
        appContext = context.getApplicationContext();
        prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public boolean hasCredentials()
    {
        return getApiId() > 0 && getApiHash() != null && !getApiHash().isEmpty();
    }

    public int getApiId()
    {
        return prefs.getInt(KEY_API_ID, 0);
    }

    @Nullable
    public String getApiHash()
    {
        return prefs.getString(KEY_API_HASH, null);
    }

    public void saveCredentials(int apiId, @NonNull String apiHash)
    {
        prefs.edit()
                .putInt(KEY_API_ID, apiId)
                .putString(KEY_API_HASH, apiHash.trim())
                .apply();
    }

    @NonNull
    public byte[] getDatabaseKey()
    {
        String stored = prefs.getString(KEY_DB_KEY, null);
        if (stored != null) {
            byte[] key = unwrap(stored);
            if (key != null && key.length > 0)
                return key;
        }

        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        prefs.edit().putString(KEY_DB_KEY, wrap(key)).apply();
        return key;
    }

    @NonNull
    public File getDatabaseDir()
    {
        return ensureDir(new File(appContext.getNoBackupFilesDir(), "telegram/db"));
    }

    @NonNull
    public File getFilesDir()
    {
        return ensureDir(new File(appContext.getNoBackupFilesDir(), "telegram/files"));
    }

    public void restoreDatabaseKey(@NonNull byte[] key)
    {
        prefs.edit().putString(KEY_DB_KEY, wrap(key)).apply();
    }

    public void clearSessionData()
    {
        deleteRecursive(new File(appContext.getNoBackupFilesDir(), "telegram"));
    }

    public void clear()
    {
        prefs.edit().clear().apply();
        clearSessionData();
    }

    @NonNull
    private static File ensureDir(@NonNull File dir)
    {
        if (!dir.exists() && !dir.mkdirs())
            throw new IllegalStateException("Unable to create " + dir);
        return dir;
    }

    private static String wrap(@NonNull byte[] data)
    {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M)
            return Base64.encodeToString(data, Base64.NO_WRAP);

        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
            byte[] iv = cipher.getIV();
            byte[] encrypted = cipher.doFinal(data);
            byte[] packed = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, packed, 0, iv.length);
            System.arraycopy(encrypted, 0, packed, iv.length, encrypted.length);
            return Base64.encodeToString(packed, Base64.NO_WRAP);
        } catch (Exception e) {
            return Base64.encodeToString(data, Base64.NO_WRAP);
        }
    }

    @Nullable
    private static byte[] unwrap(@NonNull String value)
    {
        try {
            byte[] packed = Base64.decode(value, Base64.NO_WRAP);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || packed.length < 13)
                return packed;

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(),
                    new GCMParameterSpec(128, packed, 0, 12));
            return cipher.doFinal(packed, 12, packed.length - 12);
        } catch (Exception e) {
            return null;
        }
    }

    @NonNull
    private static SecretKey getOrCreateKey() throws Exception
    {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (!keyStore.containsAlias(KEY_ALIAS)) {
            KeyGenerator generator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build());
            generator.generateKey();
        }
        return (SecretKey) keyStore.getKey(KEY_ALIAS, null);
    }

    private static void deleteRecursive(@NonNull File file)
    {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children)
                    deleteRecursive(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
