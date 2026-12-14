package com.tachibana.downloader.core.utils;

import android.net.Uri;
import android.text.TextUtils;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class TorrentUtils
{
    public static final String MAGNET_PREFIX = "magnet:";
    public static final String TORRENT_PREFIX = "torrent://";

    private TorrentUtils() {}

    public static boolean isMagnet(@Nullable String url)
    {
        return url != null && url.regionMatches(true, 0, MAGNET_PREFIX, 0, MAGNET_PREFIX.length());
    }

    public static boolean isTorrentUri(@Nullable String url)
    {
        return url != null && url.regionMatches(true, 0, TORRENT_PREFIX, 0, TORRENT_PREFIX.length());
    }

    public static boolean isTorrentLike(@Nullable String url)
    {
        return isMagnet(url) || isTorrentUri(url);
    }

    @NonNull
    public static String magnetDisplayName(@NonNull String magnet)
    {
        String dn = queryParam(magnet, "dn");
        if (!TextUtils.isEmpty(dn))
            return sanitizeFileName(dn);

        String hash = null;
        String xt = queryParam(magnet, "xt");
        if (xt != null) {
            int pos = xt.lastIndexOf(':');
            hash = pos >= 0 ? xt.substring(pos + 1) : xt;
        }
        if (TextUtils.isEmpty(hash))
            hash = "magnet";
        return sanitizeFileName("magnet-" + hash.substring(0, Math.min(12, hash.length())));
    }

    @Nullable
    private static String queryParam(@NonNull String url, @NonNull String key)
    {
        int q = url.indexOf('?');
        if (q < 0)
            return null;
        for (String part : url.substring(q + 1).split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && key.equals(part.substring(0, eq))) {
                String value = part.substring(eq + 1);
                try {
                    return Uri.decode(value);
                } catch (Exception e) {
                    return value;
                }
            }
        }
        return null;
    }

    @Nullable
    public static String torrentName(@NonNull File torrentFile)
    {
        if (torrentFile.length() > 16 * 1024 * 1024)
            return null;
        try (InputStream in = new FileInputStream(torrentFile)) {
            return torrentName(readAll(in));
        } catch (Exception e) {
            return null;
        }
    }

    @Nullable
    public static String torrentName(@NonNull byte[] data)
    {
        try {
            Object root = decode(data, new int[]{0});
            if (!(root instanceof Map))
                return null;
            Object info = ((Map<?, ?>)root).get("info");
            if (!(info instanceof Map))
                return null;
            Object name = ((Map<?, ?>)info).get("name");
            if (name instanceof String && !TextUtils.isEmpty((String)name))
                return sanitizeFileName((String)name);
        } catch (Exception ignored) {
            /* Invalid or unsupported torrent */
        }
        return null;
    }

    @NonNull
    public static String fallbackTorrentName(@NonNull String fileName)
    {
        String name = fileName;
        if (name.toLowerCase().endsWith(".torrent"))
            name = name.substring(0, name.length() - ".torrent".length());
        return sanitizeFileName(name);
    }

    @NonNull
    public static String sanitizeFileName(@NonNull String name)
    {
        String clean = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (clean.isEmpty())
            clean = "torrent";
        if (clean.length() > 200)
            clean = clean.substring(0, 200);
        return clean;
    }

    private static byte[] readAll(InputStream in) throws IOException
    {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0)
                out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static Object decode(byte[] data, int[] pos)
    {
        if (pos[0] >= data.length)
            return null;
        byte c = data[pos[0]];
        if (c == 'd') {
            pos[0]++;
            Map<String, Object> map = new LinkedHashMap<>();
            while (pos[0] < data.length && data[pos[0]] != 'e') {
                int before = pos[0];
                Object key = decode(data, pos);
                Object value = decode(data, pos);
                if (key instanceof String)
                    map.put((String)key, value);
                if (pos[0] == before)
                    break;
            }
            pos[0]++;
            return map;
        }
        if (c == 'l') {
            pos[0]++;
            List<Object> list = new ArrayList<>();
            while (pos[0] < data.length && data[pos[0]] != 'e') {
                int before = pos[0];
                list.add(decode(data, pos));
                if (pos[0] == before)
                    break;
            }
            pos[0]++;
            return list;
        }
        if (c == 'i') {
            pos[0]++;
            int start = pos[0];
            while (pos[0] < data.length && data[pos[0]] != 'e')
                pos[0]++;
            long value = Long.parseLong(new String(data, start, pos[0] - start,
                    StandardCharsets.US_ASCII));
            pos[0]++;
            return value;
        }
        if (c >= '0' && c <= '9') {
            int start = pos[0];
            while (pos[0] < data.length && data[pos[0]] != ':')
                pos[0]++;
            int len = Integer.parseInt(new String(data, start, pos[0] - start,
                    StandardCharsets.US_ASCII));
            pos[0]++;
            if (pos[0] + len > data.length)
                return null;
            String value = new String(data, pos[0], len, StandardCharsets.UTF_8);
            pos[0] += len;
            return value;
        }
        return null;
    }
}
