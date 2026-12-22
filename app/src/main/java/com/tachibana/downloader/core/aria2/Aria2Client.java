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

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/*
 * Minimal synchronous JSON-RPC client for the local aria2 daemon.
 */
public class Aria2Client
{
    private static final int CONNECT_TIMEOUT = 5000;
    private static final int READ_TIMEOUT = 20000;

    private final URL rpcUrl;
    private final String token;

    public Aria2Client(int port, @NonNull String secret) throws IOException
    {
        this.rpcUrl = new URL("http://127.0.0.1:" + port + "/jsonrpc");
        this.token = "token:" + secret;
    }

    public String addUri(@NonNull String url, @NonNull JSONObject options) throws Exception
    {
        JSONArray uris = new JSONArray();
        uris.put(url);
        JSONArray params = new JSONArray();
        params.put(uris);
        params.put(options);

        return (String) request("aria2.addUri", params);
    }

    public String addTorrent(@NonNull String torrentBase64,
                             @NonNull JSONObject options) throws Exception
    {
        JSONArray params = new JSONArray();
        params.put(torrentBase64);
        params.put(new JSONArray());
        params.put(options);

        return (String) request("aria2.addTorrent", params);
    }

    public JSONObject tellStatus(@NonNull String gid, @NonNull String... keys) throws Exception
    {
        JSONArray keyArray = new JSONArray();
        for (String k : keys)
            keyArray.put(k);
        JSONArray params = new JSONArray();
        params.put(gid);
        params.put(keyArray);

        return (JSONObject) request("aria2.tellStatus", params);
    }

    public void pause(@NonNull String gid) throws Exception
    {
        JSONArray params = new JSONArray();
        params.put(gid);
        request("aria2.pause", params);
    }

    public void unpause(@NonNull String gid) throws Exception
    {
        JSONArray params = new JSONArray();
        params.put(gid);
        request("aria2.unpause", params);
    }

    public void forcePause(@NonNull String gid) throws Exception
    {
        JSONArray params = new JSONArray();
        params.put(gid);
        request("aria2.forcePause", params);
    }

    public void forceRemove(@NonNull String gid) throws Exception
    {
        JSONArray params = new JSONArray();
        params.put(gid);
        request("aria2.forceRemove", params);
    }

    public void removeDownloadResult(@NonNull String gid) throws Exception
    {
        JSONArray params = new JSONArray();
        params.put(gid);
        request("aria2.removeDownloadResult", params);
    }

    public void purgeDownloadResult() throws Exception
    {
        request("aria2.purgeDownloadResult", new JSONArray());
    }

    public void changeGlobalOption(@NonNull JSONObject options) throws Exception
    {
        JSONArray params = new JSONArray();
        params.put(options);
        request("aria2.changeGlobalOption", params);
    }

    public void changeOption(@NonNull String gid, @NonNull JSONObject options) throws Exception
    {
        JSONArray params = new JSONArray();
        params.put(gid);
        params.put(options);
        request("aria2.changeOption", params);
    }

    public JSONObject getGlobalStat() throws Exception
    {
        return (JSONObject) request("aria2.getGlobalStat", new JSONArray());
    }

    public JSONObject getGlobalOption() throws Exception
    {
        return (JSONObject) request("aria2.getGlobalOption", new JSONArray());
    }

    public JSONObject getVersion() throws Exception
    {
        return (JSONObject) request("aria2.getVersion", new JSONArray());
    }

    public void shutdown() throws Exception
    {
        request("aria2.shutdown", new JSONArray());
    }

    public JSONArray tellActive() throws Exception
    {
        return (JSONArray) request("aria2.tellActive", new JSONArray());
    }

    public JSONArray tellWaiting(int offset, int num) throws Exception
    {
        JSONArray params = new JSONArray();
        params.put(offset);
        params.put(num);
        return (JSONArray) request("aria2.tellWaiting", params);
    }

    public JSONArray tellStopped(int offset, int num) throws Exception
    {
        JSONArray params = new JSONArray();
        params.put(offset);
        params.put(num);
        return (JSONArray) request("aria2.tellStopped", params);
    }

    /*
     * Finds a download already known to the daemon by its output file path.
     * Used to resume a paused download instead of adding a duplicate.
     */
    public String findGidByPath(@NonNull String path) throws Exception
    {
        String gid = findIn(tellActive(), path);
        if (gid != null)
            return gid;
        gid = findIn(tellWaiting(0, 1000), path);
        if (gid != null)
            return gid;
        return findIn(tellStopped(0, 1000), path);
    }

    private String findIn(JSONArray list, String path)
    {
        if (list == null)
            return null;
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null)
                continue;
            JSONArray files = o.optJSONArray("files");
            if (files == null || files.length() == 0)
                continue;
            JSONObject file = files.optJSONObject(0);
            if (file != null && path.equals(file.optString("path")))
                return o.optString("gid");
        }
        return null;
    }

    private Object request(@NonNull String method, @NonNull JSONArray params) throws Exception
    {
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return requestOnce(method, params);
            } catch (IOException e) {
                last = e;
                if (attempt < 2) {
                    try {
                        Thread.sleep(200);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw ie;
                    }
                }
            }
        }
        throw last;
    }

    private Object requestOnce(@NonNull String method, @NonNull JSONArray params) throws Exception
    {
        JSONObject req = new JSONObject();
        req.put("jsonrpc", "2.0");
        req.put("id", UUID.randomUUID().toString());
        req.put("method", method);

        JSONArray allParams = new JSONArray();
        allParams.put(token);
        for (int i = 0; i < params.length(); i++)
            allParams.put(params.get(i));
        req.put("params", allParams);

        byte[] body = req.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = (HttpURLConnection) rpcUrl.openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(CONNECT_TIMEOUT);
            conn.setReadTimeout(READ_TIMEOUT);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Connection", "close");
            conn.setFixedLengthStreamingMode(body.length);

            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }

            int code = conn.getResponseCode();
            InputStream in = (code >= 200 && code < 300) ?
                    conn.getInputStream() : conn.getErrorStream();
            String response = readAll(in);

            if (response == null || response.isEmpty())
                throw new Aria2Exception(code, "Empty aria2 response");

            JSONObject obj = new JSONObject(response);
            if (obj.has("error")) {
                JSONObject err = obj.getJSONObject("error");
                throw new Aria2Exception(err.optInt("code", -1), err.optString("message"));
            }

            return obj.opt("result");

        } catch (JSONException e) {
            throw new Aria2Exception(-1, "Invalid aria2 response: " + e.getMessage());

        } finally {
            conn.disconnect();
        }
    }

    private static String readAll(InputStream in) throws IOException
    {
        if (in == null)
            return null;
        try (InputStream input = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = input.read(buf)) > 0)
                out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }
}
