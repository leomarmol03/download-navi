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

import android.net.Uri;
import android.text.TextUtils;

import androidx.annotation.NonNull;

import java.util.Locale;

public final class TelegramUtils
{
    private TelegramUtils() {}

    @NonNull
    public static String sanitizeFileName(@NonNull String name)
    {
        String value = name.replace('\u0000', '_')
                .replace('/', '_')
                .replace('\\', '_')
                .replace(':', '_')
                .replace('*', '_')
                .replace('?', '_')
                .replace('"', '_')
                .replace('<', '_')
                .replace('>', '_')
                .replace('|', '_')
                .trim();
        while (value.startsWith("."))
            value = value.substring(1);
        if (value.isEmpty())
            value = "telegram_file";
        if (value.length() > 200)
            value = value.substring(0, 200);
        return value;
    }

    public static boolean isTelegramLink(@NonNull String url)
    {
        try {
            Uri uri = Uri.parse(url);
            String scheme = uri.getScheme();
            if (scheme != null && scheme.equalsIgnoreCase("tg"))
                return true;
            String host = uri.getHost();
            if (host == null)
                return false;
            host = host.toLowerCase(Locale.ROOT);
            return host.equals("t.me") || host.equals("telegram.me")
                    || host.equals("telegram.dog");
        } catch (Throwable t) {
            return false;
        }
    }

    @NonNull
    public static String toTmeLink(@NonNull String url)
    {
        try {
            Uri uri = Uri.parse(url);
            if (!"tg".equalsIgnoreCase(uri.getScheme()))
                return url;
            String host = uri.getHost();
            if ("resolve".equalsIgnoreCase(host)) {
                String domain = uri.getQueryParameter("domain");
                String post = uri.getQueryParameter("post");
                if (!TextUtils.isEmpty(domain))
                    return "https://t.me/" + domain + (TextUtils.isEmpty(post) ? "" : "/" + post);
            }
        } catch (Throwable ignored) {
        }
        return url;
    }

    public static boolean isHttpLink(@NonNull String url)
    {
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    @NonNull
    public static String normalizePhone(@NonNull String value)
    {
        String phone = value.trim().replace(" ", "").replace("-", "")
                .replace("(", "").replace(")", "");
        if (phone.startsWith("00"))
            phone = "+" + phone.substring(2);
        else if (!phone.startsWith("+"))
            phone = "+" + phone;
        return phone;
    }

    @NonNull
    public static String fileNameFromUrl(@NonNull String url)
    {
        try {
            String name = Uri.parse(url).getLastPathSegment();
            if (TextUtils.isEmpty(name))
                name = "download";
            return sanitizeFileName(name);
        } catch (Throwable t) {
            return "download";
        }
    }
}
