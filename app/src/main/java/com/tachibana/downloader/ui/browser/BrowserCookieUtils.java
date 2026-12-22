package com.tachibana.downloader.ui.browser;

import android.text.TextUtils;
import android.webkit.CookieManager;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

public final class BrowserCookieUtils
{
    private BrowserCookieUtils() {}

    public static String exportJson(String url) throws Exception
    {
        String cookie = CookieManager.getInstance().getCookie(url);
        if (TextUtils.isEmpty(cookie))
            return null;

        JSONObject json = new JSONObject();
        json.put("url", url);
        json.put("cookie", cookie);
        JSONArray cookies = new JSONArray();
        for (String item : cookie.split(";")) {
            String value = item.trim();
            if (isCookiePair(value))
                cookies.put(value);
        }
        json.put("cookies", cookies);
        json.put("exportedAt", System.currentTimeMillis());
        return json.toString(2);
    }

    public static int importCookies(String url, String cookieHeader) throws Exception
    {
        if (TextUtils.isEmpty(url) || TextUtils.isEmpty(cookieHeader))
            return 0;
        CookieManager manager = CookieManager.getInstance();
        int count = 0;
        for (String item : cookieHeader.split(";")) {
            String value = item.trim();
            if (!isCookiePair(value))
                continue;
            manager.setCookie(url, value);
            count++;
        }
        manager.flush();
        return count;
    }

    public static int importJson(String text) throws Exception
    {
        return importJson(text, null);
    }

    public static int importJson(String text, @Nullable String fallbackUrl) throws Exception
    {
        if (TextUtils.isEmpty(text))
            return 0;

        CookieManager manager = CookieManager.getInstance();
        int count = 0;

        if (text.trim().startsWith("[")) {
            count += importArray(new JSONArray(text), fallbackUrl, manager);
            manager.flush();
            return count;
        }

        JSONObject json = new JSONObject(text);
        String url = json.optString("url", fallbackUrl);
        if (TextUtils.isEmpty(url))
            throw new IllegalArgumentException("Missing url");

        String cookie = json.optString("cookie", null);
        if (!TextUtils.isEmpty(cookie))
            count += importHeader(url, cookie, manager);

        JSONArray cookies = json.optJSONArray("cookies");
        if (cookies != null)
            count += importArray(cookies, url, manager);

        manager.flush();
        return count;
    }

    private static int importArray(JSONArray cookies, @Nullable String fallbackUrl,
                                   CookieManager manager)
    {
        int count = 0;
        for (int i = 0; i < cookies.length(); i++) {
            Object value = cookies.opt(i);
            String url = fallbackUrl;
            String cookie = null;
            if (value instanceof String) {
                cookie = (String)value;
            } else if (value instanceof JSONObject) {
                JSONObject object = (JSONObject)value;
                url = object.optString("url", fallbackUrl);
                cookie = toSetCookie(object);
            }
            if (TextUtils.isEmpty(url) || TextUtils.isEmpty(cookie))
                continue;
            if (looksLikeSetCookie(cookie)) {
                manager.setCookie(url, cookie);
                count++;
            } else {
                count += importHeader(url, cookie, manager);
            }
        }
        return count;
    }

    private static int importHeader(String url, String header, CookieManager manager)
    {
        int count = 0;
        for (String item : header.split(";")) {
            String value = item.trim();
            if (!isCookiePair(value))
                continue;
            manager.setCookie(url, value);
            count++;
        }
        return count;
    }

    private static String toSetCookie(JSONObject object)
    {
        String name = object.optString("name", "");
        String value = object.optString("value", "");
        if (name.isEmpty())
            return null;
        StringBuilder cookie = new StringBuilder(name).append('=').append(value);
        append(cookie, "Domain", object.optString("domain", ""));
        append(cookie, "Path", object.optString("path", ""));
        append(cookie, "Expires", object.optString("expires", ""));
        if (object.optBoolean("secure", false))
            cookie.append("; Secure");
        if (object.optBoolean("httpOnly", false))
            cookie.append("; HttpOnly");
        append(cookie, "SameSite", object.optString("sameSite", ""));
        return cookie.toString();
    }

    private static void append(StringBuilder cookie, String name, String value)
    {
        if (!TextUtils.isEmpty(value))
            cookie.append("; ").append(name).append('=').append(value);
    }

    private static boolean isCookiePair(String value)
    {
        int equals = value.indexOf('=');
        if (equals <= 0)
            return false;
        String name = value.substring(0, equals).trim().toLowerCase(Locale.ROOT);
        return !name.equals("path") && !name.equals("domain") && !name.equals("expires")
                && !name.equals("max-age") && !name.equals("secure")
                && !name.equals("httponly") && !name.equals("samesite")
                && !name.equals("priority") && !name.equals("partitioned");
    }

    private static boolean looksLikeSetCookie(String value)
    {
        String[] parts = value.split(";");
        if (parts.length < 2)
            return false;
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i].trim().toLowerCase(Locale.ROOT);
            if (part.startsWith("path=") || part.startsWith("domain=")
                    || part.startsWith("expires=") || part.startsWith("max-age=")
                    || part.equals("secure") || part.equals("httponly")
                    || part.startsWith("samesite=") || part.startsWith("priority=")
                    || part.equals("partitioned"))
                return true;
        }
        return false;
    }
}
