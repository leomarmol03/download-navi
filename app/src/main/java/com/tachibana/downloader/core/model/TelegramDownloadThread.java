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

package com.tachibana.downloader.core.model;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tachibana.downloader.core.model.data.DownloadResult;
import com.tachibana.downloader.core.model.data.StatusCode;
import com.tachibana.downloader.core.model.data.entity.DownloadInfo;
import com.tachibana.downloader.core.model.data.entity.DownloadPiece;
import com.tachibana.downloader.core.settings.SettingsRepository;
import com.tachibana.downloader.core.storage.DataRepository;
import com.tachibana.downloader.core.system.FileSystemFacade;
import com.tachibana.downloader.core.telegram.TelegramClient;

import org.drinkless.tdlib.TdApi;

import java.io.File;
import java.util.UUID;

/*
 * Telegram downloads use TDLib as transport. aria2 cannot speak MTProto, so
 * Telegram media is fetched by TDLib and then copied to the selected storage.
 * HTTP links found inside messages still go through the aria2 engine.
 */
class TelegramDownloadThread implements DownloadThread
{
    private static final String TAG = TelegramDownloadThread.class.getSimpleName();
    private static final long WAIT_INTERVAL = 500;
    private static final long INFO_WRITE_INTERVAL = 1500;

    interface OnBeforeFinishedCallback {
        @NonNull
        DownloadInfo onBeforeFinished(@NonNull DownloadInfo info) throws Throwable;
    }

    private final Context appContext;
    private final UUID id;
    private final DataRepository repo;
    private final SettingsRepository pref;
    private final FileSystemFacade fs;
    private final OnBeforeFinishedCallback onBeforeFinishedCallback;

    private volatile boolean stop;
    private volatile boolean pause;
    private volatile boolean running;

    private DownloadInfo info;
    private DownloadPiece piece;
    private TelegramClient client;
    private int fileId;
    private final Object fileLock = new Object();
    private TdApi.File currentFile;
    private long lastWrite;
    private long lastBytes;
    private long lastBytesTime;
    private long speed;
    private TelegramClient.FileListener fileListener;

    TelegramDownloadThread(@NonNull Context appContext,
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
        cancelFile();
        wake();
    }

    @Override
    public void requestPause()
    {
        pause = true;
        cancelFile();
        wake();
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
        try {
            info = repo.getInfoById(id);
            if (info == null)
                return new DownloadResult(id, DownloadResult.Status.STOPPED);

            fileId = info.telegramFileId;
            if (fileId == 0) {
                fail("Telegram file id is missing");
                return new DownloadResult(id, DownloadResult.Status.STOPPED);
            }

            piece = repo.getPiece(0, id);
            if (piece != null) {
                piece.statusCode = StatusCode.STATUS_RUNNING;
                piece.statusMsg = null;
                repo.updatePiece(piece);
            }

            if (stop) {
                info.statusCode = StatusCode.STATUS_STOPPED;
                info.statusMsg = "Download cancelled";
                writeInfo();
                return new DownloadResult(id, DownloadResult.Status.STOPPED);
            }

            client = TelegramClient.getInstance(appContext);
            client.start();
            if (!client.hasCredentials()) {
                fail("Telegram API credentials are missing");
                return new DownloadResult(id, DownloadResult.Status.STOPPED);
            }
            long authDeadline = System.currentTimeMillis() + 20000;
            while (!client.isReady() && !stop && !pause
                    && System.currentTimeMillis() < authDeadline) {
                TdApi.AuthorizationState state = client.getAuthState();
                if (state instanceof TdApi.AuthorizationStateWaitPhoneNumber
                        || state instanceof TdApi.AuthorizationStateWaitCode
                        || state instanceof TdApi.AuthorizationStateWaitPassword
                        || state instanceof TdApi.AuthorizationStateClosed) {
                    break;
                }
                synchronized (fileLock) {
                    if (!client.isReady())
                        fileLock.wait(500);
                }
            }
            if (stop) {
                info.statusCode = StatusCode.STATUS_STOPPED;
                info.statusMsg = "Download cancelled";
                writeInfo();
                return new DownloadResult(id, DownloadResult.Status.STOPPED);
            }
            if (pause) {
                info.statusCode = StatusCode.STATUS_PAUSED;
                info.statusMsg = appContext.getString(com.tachibana.downloader.R.string.pause);
                writeInfo();
                return new DownloadResult(id, DownloadResult.Status.PAUSED);
            }
            if (!client.isReady()) {
                fail("Telegram session is not ready. Open Telegram and sign in.");
                return new DownloadResult(id, DownloadResult.Status.STOPPED);
            }

            info.statusCode = StatusCode.STATUS_RUNNING;
            info.statusMsg = null;
            writeInfo();

            fileListener = file -> {
                if (file.id == fileId) {
                    synchronized (fileLock) {
                        currentFile = file;
                        fileLock.notifyAll();
                    }
                }
            };
            client.addFileListener(fileListener);

            currentFile = client.getCachedFile(fileId);
            if (currentFile == null || !currentFile.local.isDownloadingCompleted)
                client.downloadFile(fileId, info.telegramPriority);

            while (!stop && !pause) {
                TdApi.File file;
                synchronized (fileLock) {
                    file = currentFile;
                }
                if (file != null) {
                    updateProgress(file);
                    if (file.local.isDownloadingCompleted)
                        break;
                }
                synchronized (fileLock) {
                    if (!stop && !pause && (currentFile == null || !currentFile.local.isDownloadingCompleted))
                        fileLock.wait(WAIT_INTERVAL);
                }
            }

            if (stop) {
                cancelFile();
                info.statusCode = StatusCode.STATUS_STOPPED;
                info.statusMsg = "Download cancelled";
                writeInfo();
                updatePieceStatus(StatusCode.STATUS_STOPPED, info.statusMsg);
                return new DownloadResult(id, DownloadResult.Status.STOPPED);
            }
            if (pause) {
                cancelFile();
                info.statusCode = StatusCode.STATUS_PAUSED;
                info.statusMsg = appContext.getString(com.tachibana.downloader.R.string.pause);
                writeInfo();
                updatePieceStatus(StatusCode.STATUS_PAUSED, info.statusMsg);
                return new DownloadResult(id, DownloadResult.Status.PAUSED);
            }

            TdApi.File file;
            synchronized (fileLock) {
                file = currentFile;
            }
            if (file == null || !file.local.isDownloadingCompleted
                    || TextUtils.isEmpty(file.local.path)) {
                fail("Telegram did not complete the file");
                return new DownloadResult(id, DownloadResult.Status.STOPPED);
            }

            return finishSuccess(file);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("Interrupted");
            return new DownloadResult(id, DownloadResult.Status.STOPPED);
        } catch (Throwable t) {
            Log.e(TAG, "Telegram download failed", t);
            fail(t.getMessage() == null ? t.toString() : t.getMessage());
            return new DownloadResult(id, DownloadResult.Status.STOPPED);
        } finally {
            if (client != null && fileListener != null)
                client.removeFileListener(fileListener);
            running = false;
        }
    }

    @NonNull
    private DownloadResult finishSuccess(@NonNull TdApi.File file) throws Throwable
    {
        File source = new File(file.local.path);
        if (!source.exists())
            throw new IllegalStateException("Telegram file not found: " + source);

        long size = source.length();
        if (info.totalBytes > 0 && size != info.totalBytes)
            throw new IllegalStateException("File size mismatch (" + size + " != " + info.totalBytes + ")");
        info.totalBytes = size;

        Uri destination = fs.createFile(info.dirPath, info.fileName, true);
        if (destination == null)
            throw new IllegalStateException("Unable to create destination file");
        fs.copyFile(Uri.fromFile(source), destination, true);
        if (fs.getFileSize(destination) != size)
            throw new IllegalStateException("Destination file size mismatch");

        info.statusCode = StatusCode.STATUS_SUCCESS;
        info.statusMsg = null;
        if (onBeforeFinishedCallback != null)
            info = onBeforeFinishedCallback.onBeforeFinished(info);

        writeInfo();
        updatePieceStatus(StatusCode.STATUS_SUCCESS, null);
        scanMedia(fs.getFileUri(info.dirPath, info.fileName));
        if (client != null)
            client.deleteFile(fileId);

        return new DownloadResult(id, DownloadResult.Status.FINISHED);
    }

    private void updateProgress(@NonNull TdApi.File file)
    {
        long total = file.size > 0 ? file.size : file.expectedSize;
        long downloaded = file.local.downloadedSize;
        if (total > 0) {
            info.totalBytes = total;
            if (piece != null)
                piece.size = total;
        }
        if (piece != null)
            piece.curBytes = downloaded;

        long now = System.currentTimeMillis();
        if (lastBytesTime > 0 && now > lastBytesTime) {
            long delta = downloaded - lastBytes;
            if (delta >= 0)
                speed = delta * 1000 / (now - lastBytesTime);
        }
        lastBytes = downloaded;
        lastBytesTime = now;

        if (piece != null) {
            piece.speed = speed;
            piece.statusCode = StatusCode.STATUS_RUNNING;
            repo.updatePiece(piece);
        }

        if (now - lastWrite >= INFO_WRITE_INTERVAL) {
            lastWrite = now;
            writeInfo();
        }
    }

    private void fail(@NonNull String message)
    {
        if (info == null)
            return;
        info.statusCode = StatusCode.STATUS_UNKNOWN_ERROR;
        info.statusMsg = message;
        writeInfo();
        updatePieceStatus(StatusCode.STATUS_UNKNOWN_ERROR, message);
    }

    private void writeInfo()
    {
        if (info == null)
            return;
        info.lastModify = System.currentTimeMillis();
        repo.updateInfo(info, false, false);
    }

    private void updatePieceStatus(int statusCode, @Nullable String message)
    {
        if (piece == null)
            return;
        piece.statusCode = statusCode;
        piece.statusMsg = message;
        piece.speed = 0;
        repo.updatePiece(piece);
    }

    private void cancelFile()
    {
        if (client != null && fileId != 0)
            client.cancelDownloadFile(fileId);
    }

    private void wake()
    {
        synchronized (fileLock) {
            fileLock.notifyAll();
        }
    }

    private void scanMedia(@Nullable Uri uri)
    {
        if (uri == null || !"file".equals(uri.getScheme()))
            return;
        try {
            MediaScannerConnection.scanFile(appContext,
                    new String[]{uri.getPath()}, null, null);
        } catch (Throwable ignored) {
        }
    }
}
