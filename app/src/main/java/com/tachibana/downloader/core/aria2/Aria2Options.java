/*
 * Copyright (C) 2024 Download Navi contributors
 *
 * This file is part of Download Navi.
 *
 * Download Navi is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Download Navi is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Download Navi.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.tachibana.downloader.core.aria2;

import android.text.TextUtils;

import androidx.annotation.NonNull;

import com.tachibana.downloader.core.settings.SettingsRepository;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/*
 * Small key=value container for aria2 per-download options.
 * Persisted in DownloadInfo.aria2Options, one option per line.
 */
public class Aria2Options
{
    private final LinkedHashMap<String, String> options = new LinkedHashMap<>();

    public Aria2Options() {}

    public static Aria2Options defaults(@NonNull SettingsRepository pref)
    {
        Aria2Options o = new Aria2Options();
        o.put("split", String.valueOf(Math.max(1, pref.aria2Split())));
        o.put("max-connection-per-server",
                String.valueOf(Math.max(1, pref.aria2MaxConnectionPerServer())));
        o.put("min-split-size", TextUtils.isEmpty(pref.aria2MinSplitSize()) ?
                "1M" : pref.aria2MinSplitSize());
        o.put("file-allocation", TextUtils.isEmpty(pref.aria2FileAllocation()) ?
                "prealloc" : pref.aria2FileAllocation());
        o.put("continue", String.valueOf(pref.aria2Continue()));
        o.put("check-integrity", String.valueOf(pref.aria2CheckIntegrity()));
        return o;
    }

    public static Aria2Options parse(String serialized)
    {
        Aria2Options o = new Aria2Options();
        if (TextUtils.isEmpty(serialized))
            return o;
        for (String line : serialized.split("\n")) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#"))
                continue;
            int eq = line.indexOf('=');
            if (eq <= 0)
                continue;
            o.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
        }
        return o;
    }

    /* Global defaults, then global custom options, then per-download overrides */
    public static Aria2Options resolve(@NonNull SettingsRepository pref, String perDownload)
    {
        Aria2Options o = defaults(pref);

        Aria2Options globalOpts = parse(pref.aria2CustomOptions());
        for (Map.Entry<String, String> e : globalOpts.options.entrySet())
            o.put(e.getKey(), e.getValue());

        Aria2Options custom = parse(perDownload);
        for (Map.Entry<String, String> e : custom.options.entrySet())
            o.put(e.getKey(), e.getValue());

        return o;
    }

    public void put(String key, String value)
    {
        if (TextUtils.isEmpty(key) || value == null)
            return;
        options.put(key, value);
    }

    public String get(String key)
    {
        return options.get(key);
    }

    public boolean getBoolean(String key, boolean def)
    {
        String v = options.get(key);
        return v == null ? def : Boolean.parseBoolean(v);
    }

    public JSONObject toJson() throws JSONException
    {
        JSONObject json = new JSONObject();
        for (Map.Entry<String, String> e : options.entrySet())
            json.put(e.getKey(), e.getValue());
        return json;
    }

    @NonNull
    @Override
    public String toString()
    {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : options.entrySet()) {
            if (sb.length() > 0)
                sb.append('\n');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }
}
