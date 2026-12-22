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

package com.tachibana.downloader.core.model;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.text.TextUtils;
import android.webkit.CookieManager;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tachibana.downloader.core.aria2.Aria2Binary;
import com.tachibana.downloader.core.aria2.Aria2Client;
import com.tachibana.downloader.core.aria2.Aria2Daemon;
import com.tachibana.downloader.core.aria2.Aria2Exception;
import com.tachibana.downloader.core.aria2.Aria2Options;
import com.tachibana.downloader.core.log.AppLog;
import com.tachibana.downloader.core.model.data.DownloadResult;
import com.tachibana.downloader.core.model.data.StatusCode;
import com.tachibana.downloader.core.model.data.entity.DownloadInfo;
import com.tachibana.downloader.core.model.data.entity.DownloadPiece;
import com.tachibana.downloader.core.model.data.entity.Header;
import com.tachibana.downloader.core.settings.SettingsRepository;
import com.tachibana.downloader.core.torrent.TorrentTrackers;
import com.tachibana.downloader.core.storage.DataRepository;
import com.tachibana.downloader.core.system.FileSystemFacade;
import com.tachibana.downloader.core.system.StorageUtils;
import com.tachibana.downloader.core.utils.TorrentUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.UUID;

/*
 * Download engine backed by the aria2c daemon (JSON-RPC).
 *
 * aria2 can only write to real filesystem paths, so the file is downloaded into the
 * app private storage first and then moved to the user selected directory (SAF or
 * filesystem) through FileSystemFacade. This keeps the SAF permission grant in place.
 */
class Aria2DownloadThread implements DownloadThread
{
    private static final String TAG = Aria2DownloadThread.class.getSimpleName();

    private static final long POLL_INTERVAL = 500;
    private static final long INFO_WRITE_INTERVAL = 2000;

    private final Context appContext;
    private final UUID id;
    private final DataRepository repo;
    private final SettingsRepository pref;
    private final FileSystemFacade fs;
    private final OnBeforeFinishedCallback onBeforeFinishedCallback;

    interface OnBeforeFinishedCallback {
        @NonNull
        DownloadInfo onBeforeFinished(@NonNull DownloadInfo info) throws Throwable;
    }

    private volatile boolean stop;
    private volatile boolean pause;
    private volatile boolean running;

    private DownloadInfo info;
    private DownloadPiece piece;
    private String gid;
    private File tmpDir;
    private File downloadDir;
    private File outFile;
    private File lastOutput;
    private boolean directMode;
    private boolean torrentLike;

    Aria2DownloadThread(@NonNull Context appContext,
                        @NonNull UUID id,
                        @NonNull DataRepository repo,
                        @NonNull SettingsRepository pref,
                        @NonNull FileSystemFacade fs,
                        OnBeforeFinishedCallback callback)
    {
        this.appContext = appContext.getApplicationContext();
        this.id = id;
        this.repo = repo;
        this.pref = pref;
        this.fs = fs;
        this.onBeforeFinishedCallback = callback;
    }

    @Override
    public void requestStop()
    {
        stop = true;
        AppLog.i(TAG, "stop requested id=" + id + " gid=" + gid);
    }

    @Override
    public void requestPause()
    {
        pause = true;
        Log.i(TAG, "Pause requested: id=" + id + ", gid=" + gid);
        AppLog.i(TAG, "pause requested id=" + id + " gid=" + gid);
    }

    @Override
    public boolean isRunning()
    {
        return running;
    }

    @Override
    public DownloadResult call() throws Exception
    {
        running = true;
        Aria2Daemon daemon = Aria2Daemon.getInstance(appContext);
        try {
            info = repo.getInfoById(id);
            if (info == null)
                return new DownloadResult(id, DownloadResult.Status.STOPPED);

            AppLog.i(TAG, "call id=" + id + " status=" + info.statusCode +
                    " engine=" + info.engine + " file=" + info.fileName);

            if (stop) {
                info.statusCode = StatusCode.STATUS_STOPPED;
                info.statusMsg = "Download cancelled";
                writeInfo();
                return new DownloadResult(id, DownloadResult.Status.STOPPED);
            }

            torrentLike = TorrentUtils.isTorrentLike(info.url);
            info.statusCode = torrentLike ? StatusCode.STATUS_FETCH_METADATA : StatusCode.STATUS_RUNNING;
            info.statusMsg = null;
            writeInfo();
            AppLog.i(TAG, "status -> RUNNING id=" + id);

            Aria2Client client = daemon.getClient();

            tmpDir = new File(Aria2Binary.getTempRoot(appContext), id.toString());
            if (!tmpDir.exists() && !tmpDir.mkdirs())
                throw new IOException("Unable to create " + tmpDir);

            File directDir = StorageUtils.resolveRealDir(appContext, info.dirPath);
            if (directDir != null && !directDir.exists() && !directDir.mkdirs())
                directDir = null;
            directMode = directDir != null;
            downloadDir = directMode ? directDir : tmpDir;
            outFile = new File(downloadDir, info.fileName);
            AppLog.i(TAG, "target id=" + id + " direct=" + directMode +
                    " dir=" + downloadDir + " out=" + outFile.getName() +
                    " torrent=" + torrentLike);

            /*
             * Native-engine partial files are not guaranteed to be contiguous.
             * Drop them before aria2 resumes, otherwise aria2 would treat holes as data.
             */
            boolean legacy = info.engine != DownloadInfo.ENGINE_ARIA2;
            if (legacy) {
                AppLog.i(TAG, "migrating legacy download id=" + id);
                if (outFile.exists() && !outFile.isDirectory())
                    outFile.delete();
                //noinspection ResultOfMethodCallIgnored
                new File(outFile.getAbsolutePath() + ".aria2").delete();
                info.engine = DownloadInfo.ENGINE_ARIA2;
            }
            if (info.getNumPieces() != 1) {
                info.setNumPieces(1);
                repo.updateInfo(info, false, true);
            } else if (legacy) {
                repo.updateInfo(info, false, true);
            }

            piece = repo.getPiece(0, id);
            if (piece != null) {
                piece.statusCode = StatusCode.STATUS_RUNNING;
                piece.statusMsg = null;
                repo.updatePiece(piece);
            }

            if (!attach(client, daemon, outFile))
                return new DownloadResult(id, DownloadResult.Status.STOPPED);

            AppLog.i(TAG, "attached id=" + id + " gid=" + gid);
            String lastState = null;
            long lastInfoWrite = 0;
            int ioErrors = 0;
            while (true) {
                if (stop) {
                    safeForceRemove(client);
                    safeRemoveDownloadResult(client, gid);
                    daemon.removeGid(id);
                    deletePartial();
                    info.statusCode = StatusCode.STATUS_STOPPED;
                    info.statusMsg = "Download cancelled";
                    writeInfo();
                    return new DownloadResult(id, DownloadResult.Status.STOPPED);
                }

                if (pause) {
                    AppLog.i(TAG, "pause loop id=" + id + " gid=" + gid);
                    boolean paused = false;
                    try {
                        client.pause(gid);
                        paused = true;
                    } catch (Exception e) {
                        try {
                            client.forcePause(gid);
                            paused = true;
                        } catch (Exception e2) {
                            Log.w(TAG, "Unable to pause " + gid + ": " + e2.getMessage());
                        }
                    }
                    if (paused) {
                        try {
                            for (int i = 0; i < 20; i++) {
                                JSONObject st = client.tellStatus(gid, "status");
                                if ("paused".equals(st.optString("status")))
                                    break;
                                Thread.sleep(100);
                            }
                        } catch (Exception e) {
                            /* Pause RPC already succeeded; the next poll will confirm it */
                        }
                        info.statusCode = StatusCode.STATUS_PAUSED;
                        info.statusMsg = "Download paused";
                        Log.i(TAG, "Paused gid=" + gid);
                        AppLog.i(TAG, "paused id=" + id + " gid=" + gid);
                        writeInfo();
                        return new DownloadResult(id, DownloadResult.Status.PAUSED);
                    }
                    info.statusCode = StatusCode.STATUS_UNKNOWN_ERROR;
                    info.statusMsg = "Unable to pause aria2 download";
                    AppLog.e(TAG, "pause failed id=" + id + " gid=" + gid);
                    writeInfo();
                    return new DownloadResult(id, DownloadResult.Status.FINISHED);
                }

                JSONObject status;
                try {
                    status = client.tellStatus(gid, "status", "completedLength",
                            "totalLength", "downloadSpeed", "connections",
                            "errorCode", "errorMessage");
                    ioErrors = 0;
                } catch (Exception e) {
                    if (stop || pause)
                        continue;
                    if (e instanceof Aria2Exception && ((Aria2Exception)e).code == 1) {
                        AppLog.w(TAG, "gid lost, re-attaching id=" + id + " gid=" + gid);
                        client = daemon.getClient();
                        if (!attach(client, daemon, outFile))
                            return new DownloadResult(id, DownloadResult.Status.STOPPED);
                        AppLog.i(TAG, "re-attached id=" + id + " gid=" + gid);
                        lastState = null;
                        continue;
                    }
                    if (++ioErrors >= 10)
                        throw e;
                    AppLog.w(TAG, "poll error id=" + id + " attempt=" + ioErrors +
                            ": " + e.getMessage());
                    Thread.sleep(500);
                    continue;
                }
                String state = status.optString("status");
                long completed = status.optLong("completedLength");
                long total = status.optLong("totalLength");
                long speed = status.optLong("downloadSpeed");
                int connections = status.optInt("connections");

                if (!state.equals(lastState)) {
                    AppLog.i(TAG, "state id=" + id + " gid=" + gid + " -> " + state +
                            " completed=" + completed + "/" + total +
                            " speed=" + speed + " conn=" + connections);
                    lastState = state;
                }

                if (total > 0) {
                    info.totalBytes = total;
                    if (info.statusCode == StatusCode.STATUS_FETCH_METADATA) {
                        info.statusCode = StatusCode.STATUS_RUNNING;
                        writeInfo();
                    }
                }
                updatePiece(completed, speed, connections, total);

                long now = System.currentTimeMillis();
                if (now - lastInfoWrite >= INFO_WRITE_INTERVAL) {
                    writeInfo();
                    lastInfoWrite = now;
                }

                if ("complete".equals(state)) {
                    return finishSuccess(client, daemon);
                } else if ("error".equals(state)) {
                    int code = status.optInt("errorCode");
                    String msg = status.optString("errorMessage");
                    throw new Aria2Exception(code, msg);
                } else if ("removed".equals(state)) {
                    daemon.removeGid(id);
                    safeRemoveDownloadResult(client, gid);
                    deletePartial();
                    info.statusCode = StatusCode.STATUS_STOPPED;
                    info.statusMsg = "Removed";
                    writeInfo();
                    return new DownloadResult(id, DownloadResult.Status.STOPPED);
                }

                Thread.sleep(POLL_INTERVAL);
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            info.statusCode = StatusCode.STATUS_STOPPED;
            info.statusMsg = "Download cancelled";
            AppLog.w(TAG, "interrupted id=" + id);
            writeInfo();
            return new DownloadResult(id, DownloadResult.Status.STOPPED);

        } catch (Throwable t) {
            AppLog.e(TAG, "error id=" + id, t);
            if (t instanceof MoveException || t instanceof UncompressArchiveException) {
                cleanupAfterFinalizeFailure();
                info.statusCode = StatusCode.STATUS_UNKNOWN_ERROR;
                info.statusMsg = t.getMessage();
                writeInfo();
                throw (Exception)t;
            }
            handleError(t);
            return new DownloadResult(id, DownloadResult.Status.FINISHED);

        } finally {
            running = false;
            stop = false;
            pause = false;
        }
    }

    /*
     * Adds the URI or resumes an existing gid. Returns false if the download must stop.
     */
    private boolean attach(Aria2Client client, Aria2Daemon daemon, File outFile) throws Exception
    {
        String existingGid = daemon.getGid(id);
        if (existingGid != null) {
            try {
                JSONObject st = client.tellStatus(existingGid, "status");
                String state = st.optString("status");
                AppLog.i(TAG, "attach existing id=" + id + " gid=" + existingGid +
                        " state=" + state);
                if ("paused".equals(state)) {
                    client.unpause(existingGid);
                    gid = existingGid;
                    return true;
                } else if ("active".equals(state) || "waiting".equals(state) ||
                        "complete".equals(state)) {
                    gid = existingGid;
                    return true;
                }
            } catch (Exception e) {
                daemon.removeGid(id);
            }
        }

        if (!torrentLike) {
            String found = client.findGidByPath(outFile.getAbsolutePath());
            if (found != null) {
                try {
                    JSONObject st = client.tellStatus(found, "status");
                    String state = st.optString("status");
                    AppLog.i(TAG, "found id=" + id + " gid=" + found + " state=" + state);
                    if ("paused".equals(state)) {
                        client.unpause(found);
                        gid = found;
                        daemon.putGid(id, gid);
                        return true;
                    } else if ("error".equals(state))
                        client.removeDownloadResult(found);
                    else {
                        gid = found;
                        daemon.putGid(id, gid);
                        return true;
                    }
                } catch (Exception e) {
                    /* Fall through and add a new URI */
                }
            }
        }

        JSONObject options = buildOptions(outFile);
        if (TorrentUtils.isTorrentUri(info.url)) {
            File torrent = new File(info.url.substring(TorrentUtils.TORRENT_PREFIX.length()));
            if (!torrent.exists())
                throw new IOException("Torrent file not found: " + torrent);
            String base64 = Base64.encodeToString(readAllBytes(torrent), Base64.NO_WRAP);
            gid = client.addTorrent(base64, options);
            AppLog.i(TAG, "addTorrent id=" + id + " gid=" + gid + " file=" + torrent);
        } else {
            try {
                gid = client.addUri(info.url, options);
            } catch (Aria2Exception e) {
                if (e.code == 11) {
                    /* Same file is already being downloaded */
                    String active = client.findGidByPath(outFile.getAbsolutePath());
                    if (active == null)
                        throw e;
                    gid = active;
                } else {
                    throw e;
                }
            }
            AppLog.i(TAG, "addUri id=" + id + " gid=" + gid + " url=" + info.url);
        }
        daemon.putGid(id, gid);
        return true;
    }

    private DownloadResult finishSuccess(Aria2Client client, Aria2Daemon daemon) throws Throwable
    {
        File file = resolveActualOutput(client);
        if (!file.exists())
            throw new IOException("Downloaded file not found: " + file);

        AppLog.i(TAG, "finish id=" + id + " file=" + file + " size=" + file.length() +
                " direct=" + directMode);

        if (!file.isDirectory()) {
            if (info.totalBytes > 0 && file.length() != info.totalBytes)
                throw new IOException("File size mismatch (" + file.length() +
                        " != " + info.totalBytes + ")");
            if (info.totalBytes <= 0)
                info.totalBytes = file.length();
        }

        if (!directMode) {
            if (file.isDirectory())
                moveDirToFinal(file);
            else
                fs.moveFile(Uri.fromFile(file.getParentFile()), file.getName(),
                        info.dirPath, info.fileName, true);
        }

        lastOutput = directMode ? file : finalOutputFile();

        info.statusCode = StatusCode.STATUS_SUCCESS;
        info.statusMsg = null;

        if (onBeforeFinishedCallback != null && !file.isDirectory()) {
            info = onBeforeFinishedCallback.onBeforeFinished(info);
            File moved = finalOutputFile();
            if (moved != null)
                lastOutput = moved;
        } else if (file.isDirectory()) {
            AppLog.i(TAG, "skip move/uncompress callback for directory id=" + id);
        }

        File scan = finalOutputFile();
        if (scan == null || !scan.exists())
            scan = file;
        scanMedia(scan);

        writeInfo();
        updatePieceStatus(info.statusCode, null);
        daemon.removeGid(id);
        safeRemoveDownloadResult(client, gid);
        deleteTmp();

        return new DownloadResult(id, DownloadResult.Status.FINISHED);
    }

    private File resolveActualOutput(Aria2Client client)
    {
        try {
            JSONObject st = client.tellStatus(gid, "files", "bittorrent");
            JSONArray files = st.optJSONArray("files");
            if (files != null && files.length() > 0) {
                String path = files.getJSONObject(0).optString("path");
                if (!TextUtils.isEmpty(path)) {
                    File f = new File(path);
                    String torrentName = null;
                    JSONObject bt = st.optJSONObject("bittorrent");
                    if (bt != null) {
                        JSONObject info = bt.optJSONObject("info");
                        if (info != null)
                            torrentName = info.optString("name", null);
                    }
                    if (torrentName != null && !torrentName.equals(f.getName())) {
                        File parent = f.getParentFile();
                        if (parent != null)
                            return parent;
                    }
                    if (files.length() == 1)
                        return f;
                    File parent = f.getParentFile();
                    if (parent != null)
                        return parent;
                }
            }
        } catch (Exception ignored) {
            /* Fall back to the expected output */
        }
        return outFile;
    }

    private void moveDirToFinal(File srcDir) throws IOException
    {
        if ("file".equals(info.dirPath.getScheme())) {
            File destRoot = new File(info.dirPath.getPath());
            File dest = new File(destRoot, info.fileName);
            if (dest.exists())
                deleteRecursive(dest);
            if (!srcDir.renameTo(dest))
                copyRecursive(srcDir, dest);
            deleteRecursive(srcDir);
        } else {
            copyDirToSaf(srcDir, info.dirPath, "");
            deleteRecursive(srcDir);
        }
    }

    private void copyDirToSaf(File srcDir, Uri destRoot, String relative) throws IOException
    {
        File[] children = srcDir.listFiles();
        if (children == null)
            return;
        for (File child : children) {
            String rel = relative.isEmpty() ? child.getName() : relative + "/" + child.getName();
            if (child.isDirectory()) {
                fs.mkdirs(destRoot, rel);
                copyDirToSaf(child, destRoot, rel);
            } else {
                Uri dest = fs.createFile(rel, destRoot, true);
                if (dest == null)
                    throw new IOException("Cannot create destination file: " + rel);
                fs.copyFile(Uri.fromFile(child), dest, true);
            }
        }
    }

    private static void copyRecursive(File src, File dest) throws IOException
    {
        if (src.isDirectory()) {
            if (!dest.exists() && !dest.mkdirs())
                throw new IOException("Cannot create directory: " + dest);
            File[] children = src.listFiles();
            if (children != null) {
                for (File child : children)
                    copyRecursive(child, new File(dest, child.getName()));
            }
        } else {
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = new FileOutputStream(dest)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0)
                    out.write(buf, 0, n);
            }
        }
    }

    private static void deleteRecursive(File file)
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

    private void scanMedia(File file)
    {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children)
                    scanMedia(child);
            }
        } else {
            MediaScannerConnection.scanFile(appContext,
                    new String[]{file.getAbsolutePath()}, null, null);
        }
    }

    private static byte[] readAllBytes(File file) throws IOException
    {
        try (InputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0)
                out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private JSONObject buildOptions(File outFile) throws Exception
    {
        Aria2Options resolved = Aria2Options.resolve(pref, info.aria2Options);
        JSONObject json = resolved.toJson();

        json.put("dir", downloadDir.getAbsolutePath());
        if (!torrentLike)
            json.put("out", outFile.getName());
        json.put("max-tries", String.valueOf(info.retry ?
                Math.max(1, pref.maxDownloadRetries()) : 1));

        if (!TextUtils.isEmpty(info.userAgent))
            json.put("user-agent", info.userAgent);

        JSONArray headers = new JSONArray();
        boolean hasCookie = false;
        String referer = null;
        List<Header> stored = repo.getHeadersById(id);
        if (stored != null) {
            for (Header header : stored) {
                if (header.name == null || header.value == null)
                    continue;
                if ("ETag".equalsIgnoreCase(header.name))
                    continue;
                if ("Cookie".equalsIgnoreCase(header.name))
                    hasCookie = true;
                if ("Referer".equalsIgnoreCase(header.name))
                    referer = header.value;
                headers.put(header.name + ": " + header.value);
            }
        }
        if (!hasCookie && !torrentLike) {
            try {
                String cookie = CookieManager.getInstance().getCookie(info.url);
                if (TextUtils.isEmpty(cookie) && !TextUtils.isEmpty(referer))
                    cookie = CookieManager.getInstance().getCookie(referer);
                if (!TextUtils.isEmpty(cookie))
                    headers.put("Cookie: " + cookie);
            } catch (Exception ignored) {
                /* No WebView cookies available */
            }
        }
        if (headers.length() > 0)
            json.put("header", headers);

        if (torrentLike) {
            json.put("bt-tracker", TorrentTrackers.merge(json.optString("bt-tracker", "")));
            json.put("bt-tracker-connect-timeout", "10");
            json.put("bt-tracker-timeout", "10");
            json.put("bt-enable-lpd", "true");
            json.put("enable-dht", "true");
            json.put("enable-peer-exchange", "true");
            json.put("bt-max-peers", "100");
        }

        if (!TextUtils.isEmpty(info.checksum)) {
            String checksum = info.checksum.trim();
            String lower = checksum.toLowerCase();
            if (lower.startsWith("sha256:"))
                checksum = "sha-256=" + checksum.substring(7);
            else if (lower.startsWith("sha-256:"))
                checksum = "sha-256=" + checksum.substring(8);
            else if (lower.startsWith("md5:"))
                checksum = "md5=" + checksum.substring(4);
            else if (checksum.length() == 64)
                checksum = "sha-256=" + checksum;
            else if (checksum.length() == 32)
                checksum = "md5=" + checksum;
            json.put("checksum", checksum);
        }

        return json;
    }

    private void updatePiece(long completed, long speed, int connections, long total)
    {
        if (piece == null)
            return;
        piece.curBytes = completed;
        piece.speed = speed;
        piece.connections = connections;
        if (total > 0)
            piece.size = total;
        piece.statusCode = StatusCode.STATUS_RUNNING;
        repo.updatePiece(piece);
    }

    private void updatePieceStatus(int statusCode, String msg)
    {
        if (piece == null)
            return;
        piece.statusCode = statusCode;
        piece.statusMsg = msg;
        piece.speed = 0;
        piece.connections = 0;
        repo.updatePiece(piece);
    }

    private void handleError(Throwable t)
    {
        int code = t instanceof Aria2Exception ? ((Aria2Exception) t).code : -1;
        String msg = t.getMessage();

        Aria2Daemon daemon = Aria2Daemon.getInstance(appContext);
        String currentGid = gid != null ? gid : daemon.getGid(id);
        if (currentGid != null) {
            try {
                Aria2Client client = daemon.getClient();
                safeRemoveDownloadResult(client, currentGid);
            } catch (Exception e) {
                /* Ignore */
            }
        }
        daemon.removeGid(id);

        boolean retryable = isRetryable(code);
        int mapped = mapErrorCode(code);
        if (retryable && info.retry && info.numFailed < pref.maxDownloadRetries()) {
            info.numFailed++;
            info.statusCode = StatusCode.STATUS_WAITING_TO_RETRY;
            info.statusMsg = msg;
            updatePieceStatus(info.statusCode, msg);

        } else {
            info.statusCode = mapped;
            info.statusMsg = msg;
            updatePieceStatus(info.statusCode, msg);
            if (pref.deleteFileIfError() || mapped == StatusCode.STATUS_CHECKSUM_ERROR) {
                deletePartial();
                deleteFinalOutput();
            }
        }

        writeInfo();
        Log.i(TAG, "id=" + id + ", aria2 error code=" + code + ", msg=" + msg +
                ", status=" + info.statusCode);
        AppLog.e(TAG, "handleError id=" + id + " code=" + code + " msg=" + msg +
                " status=" + info.statusCode + " retryable=" + retryable);
    }

    private static boolean isRetryable(int code)
    {
        switch (code) {
            case 1:   /* unknown */
            case 2:   /* timeout */
            case 5:   /* speed too slow */
            case 6:   /* network problem */
            case 19:  /* name resolution failed */
            case 29:  /* remote server unable to handle request */
                return true;
            default:
                return false;
        }
    }

    private static int mapErrorCode(int code)
    {
        switch (code) {
            case 9:
                return StatusCode.STATUS_INSUFFICIENT_SPACE_ERROR;
            case 13:
            case 15:
            case 16:
            case 17:
            case 18:
                return StatusCode.STATUS_FILE_ERROR;
            case 23:
                return StatusCode.STATUS_TOO_MANY_REDIRECTS;
            case 24:
                return 401;
            case 32:
                return StatusCode.STATUS_CHECKSUM_ERROR;
            default:
                return StatusCode.STATUS_UNKNOWN_ERROR;
        }
    }

    private void safeForceRemove(Aria2Client client)
    {
        if (client == null || gid == null)
            return;
        try {
            client.forceRemove(gid);
        } catch (Exception e) {
            /* Ignore */
        }
    }

    private void safeRemoveDownloadResult(Aria2Client client, String gid)
    {
        if (client == null || gid == null)
            return;
        try {
            client.removeDownloadResult(gid);
        } catch (Exception e) {
            /* Ignore */
        }
    }

    private void writeInfo()
    {
        if (info == null)
            return;
        info.lastModify = System.currentTimeMillis();
        repo.updateInfo(info, false, false);
    }

    private void deletePartial()
    {
        if (directMode && outFile != null) {
            deleteRecursive(outFile);
            //noinspection ResultOfMethodCallIgnored
            new File(outFile.getAbsolutePath() + ".aria2").delete();
        }
        deleteTmp();
    }

    @Nullable
    private File finalOutputFile()
    {
        if (info == null || info.dirPath == null || info.fileName == null)
            return null;
        if ("file".equals(info.dirPath.getScheme()))
            return new File(info.dirPath.getPath(), info.fileName);
        return null;
    }

    private void deleteFinalOutput()
    {
        if (lastOutput != null) {
            deleteRecursive(lastOutput);
            //noinspection ResultOfMethodCallIgnored
            new File(lastOutput.getAbsolutePath() + ".aria2").delete();
            return;
        }

        if (directMode || info == null || info.dirPath == null || info.fileName == null)
            return;

        if ("file".equals(info.dirPath.getScheme())) {
            deleteRecursive(new File(info.dirPath.getPath(), info.fileName));
        } else {
            try {
                Uri file = fs.getFileUri(info.dirPath, info.fileName);
                if (file != null)
                    fs.deleteFile(file);
            } catch (Exception e) {
                Log.w(TAG, "Unable to delete failed download: " + e.getMessage());
            }
        }
    }

    private void deleteTmp()
    {
        if (tmpDir != null)
            deleteRecursive(tmpDir);
    }

    private void cleanupAfterFinalizeFailure()
    {
        Aria2Daemon daemon = Aria2Daemon.getInstance(appContext);
        daemon.removeGid(id);
        try {
            safeRemoveDownloadResult(daemon.getClient(), gid);
        } catch (Exception e) {
            /* The daemon may already be gone */
        }
        deleteTmp();
    }
}
