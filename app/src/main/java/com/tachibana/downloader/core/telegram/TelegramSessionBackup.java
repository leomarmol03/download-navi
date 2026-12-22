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

import android.util.Base64;

import androidx.annotation.NonNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/*
 * Portable Telegram session backup. The TDLib database key is exported raw and
 * the whole archive is encrypted with a user passphrase, so it can be restored
 * on another device without the original Android Keystore.
 */
public final class TelegramSessionBackup
{
    private static final byte[] MAGIC = {'T', 'G', 'S', '1'};
    private static final int SALT_LENGTH = 16;
    private static final int IV_LENGTH = 12;
    private static final int ITERATIONS = 120000;
    private static final String META = "meta.properties";
    private static final String DB_PREFIX = "db/";

    private TelegramSessionBackup() {}

    public static void export(@NonNull OutputStream output,
                              @NonNull TelegramSessionStore store,
                              @NonNull char[] passphrase) throws Exception
    {
        byte[] zip = buildZip(store);
        byte[] salt = new byte[SALT_LENGTH];
        byte[] iv = new byte[IV_LENGTH];
        SecureRandom random = new SecureRandom();
        random.nextBytes(salt);
        random.nextBytes(iv);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, derive(passphrase, salt),
                new GCMParameterSpec(128, iv));
        byte[] encrypted = cipher.doFinal(zip);

        output.write(MAGIC);
        output.write(salt);
        output.write(iv);
        output.write(encrypted);
        output.flush();
    }

    public static void importFrom(@NonNull InputStream input,
                                  @NonNull TelegramSessionStore store,
                                  @NonNull char[] passphrase) throws Exception
    {
        byte[] data = readAll(input);
        if (data.length < MAGIC.length + SALT_LENGTH + IV_LENGTH + 16)
            throw new IOException("Invalid session file");
        for (int i = 0; i < MAGIC.length; i++) {
            if (data[i] != MAGIC[i])
                throw new IOException("Invalid session file");
        }

        byte[] salt = new byte[SALT_LENGTH];
        byte[] iv = new byte[IV_LENGTH];
        System.arraycopy(data, MAGIC.length, salt, 0, salt.length);
        System.arraycopy(data, MAGIC.length + salt.length, iv, 0, iv.length);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, derive(passphrase, salt),
                new GCMParameterSpec(128, iv));
        int offset = MAGIC.length + salt.length + iv.length;
        byte[] zip = cipher.doFinal(data, offset, data.length - offset);

        List<Entry> entries = unzip(zip);
        Entry metaEntry = null;
        for (Entry entry : entries) {
            if (META.equals(entry.name)) {
                metaEntry = entry;
                break;
            }
        }
        if (metaEntry == null)
            throw new IOException("Missing session metadata");

        Properties meta = new Properties();
        meta.load(new ByteArrayInputStream(metaEntry.data));
        int apiId;
        try {
            apiId = Integer.parseInt(meta.getProperty("api_id", "0"));
        } catch (NumberFormatException e) {
            throw new IOException("Invalid API ID");
        }
        String apiHash = meta.getProperty("api_hash", "").trim();
        byte[] dbKey;
        try {
            dbKey = Base64.decode(meta.getProperty("db_key", ""), Base64.NO_WRAP);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid database key");
        }
        if (apiId <= 0 || apiHash.isEmpty() || dbKey.length != 32)
            throw new IOException("Incomplete session metadata");

        store.clearSessionData();
        store.saveCredentials(apiId, apiHash);
        store.restoreDatabaseKey(dbKey);
        File dbDir = store.getDatabaseDir();
        String root = dbDir.getCanonicalPath() + File.separator;
        for (Entry entry : entries) {
            if (!entry.name.startsWith(DB_PREFIX) || entry.name.endsWith("/"))
                continue;
            File target = new File(dbDir, entry.name.substring(DB_PREFIX.length()));
            if (!target.getCanonicalPath().startsWith(root))
                throw new IOException("Invalid session path");
            File parent = target.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs())
                throw new IOException("Unable to create session directory");
            try (FileOutputStream out = new FileOutputStream(target)) {
                out.write(entry.data);
            }
        }
    }

    private static byte[] buildZip(@NonNull TelegramSessionStore store) throws Exception
    {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            Properties meta = new Properties();
            meta.setProperty("api_id", String.valueOf(store.getApiId()));
            meta.setProperty("api_hash", store.getApiHash() == null ? "" : store.getApiHash());
            meta.setProperty("db_key", Base64.encodeToString(store.getDatabaseKey(),
                    Base64.NO_WRAP));
            meta.setProperty("format", "1");
            ByteArrayOutputStream metaBytes = new ByteArrayOutputStream();
            meta.store(metaBytes, null);
            put(zip, META, metaBytes.toByteArray());
            addDirectory(zip, store.getDatabaseDir(), DB_PREFIX);
        }
        return buffer.toByteArray();
    }

    private static void addDirectory(@NonNull ZipOutputStream zip, @NonNull File dir,
                                     @NonNull String prefix) throws IOException
    {
        File[] files = dir.listFiles();
        if (files == null)
            return;
        for (File file : files) {
            if (file.isDirectory()) {
                addDirectory(zip, file, prefix + file.getName() + "/");
            } else if (file.isFile()) {
                try (FileInputStream in = new FileInputStream(file)) {
                    put(zip, prefix + file.getName(), readAll(in));
                }
            }
        }
    }

    private static void put(@NonNull ZipOutputStream zip, @NonNull String name,
                            @NonNull byte[] data) throws IOException
    {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(data);
        zip.closeEntry();
    }

    private static List<Entry> unzip(@NonNull byte[] data) throws IOException
    {
        List<Entry> entries = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory())
                    continue;
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                int count;
                while ((count = zip.read(buffer)) > 0)
                    out.write(buffer, 0, count);
                entries.add(new Entry(entry.getName(), out.toByteArray()));
            }
        }
        return entries;
    }

    private static SecretKey derive(@NonNull char[] passphrase, @NonNull byte[] salt)
            throws Exception
    {
        PBEKeySpec spec = new PBEKeySpec(passphrase, salt, ITERATIONS, 256);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1");
            return new SecretKeySpec(factory.generateSecret(spec).getEncoded(), "AES");
        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] readAll(@NonNull InputStream input) throws IOException
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) > 0)
            out.write(buffer, 0, count);
        return out.toByteArray();
    }

    private static final class Entry
    {
        final String name;
        final byte[] data;

        Entry(String name, byte[] data)
        {
            this.name = name;
            this.data = data;
        }
    }
}
