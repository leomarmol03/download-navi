package com.tachibana.downloader.core.model;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;

import com.tachibana.downloader.core.model.data.DownloadResult;
import com.tachibana.downloader.core.model.data.StatusCode;
import com.tachibana.downloader.core.model.data.entity.DownloadInfo;
import com.tachibana.downloader.core.settings.SettingsRepository;
import com.tachibana.downloader.core.storage.DataRepository;
import com.tachibana.downloader.core.system.FileSystemFacade;
import com.tachibana.downloader.core.system.SystemFacade;

import java.util.UUID;
import java.util.concurrent.Callable;

/** Selects the configured backend off the main thread, without blocking service startup. */
final class DownloadThreadFactory implements DownloadThread {
    private static final String TAG = "DownloadThreadFactory";
    private final Context context;
    private final UUID id;
    private final DataRepository repo;
    private final SettingsRepository pref;
    private final FileSystemFacade fs;
    private final SystemFacade systemFacade;
    private final DownloadThreadImpl.OnBeforeFinishedCallback callback;
    private volatile DownloadThread delegate;
    private volatile boolean pauseRequested;
    private volatile boolean stopRequested;
    private volatile boolean running;

    DownloadThreadFactory(@NonNull Context context, @NonNull UUID id,
                          @NonNull DataRepository repo, @NonNull SettingsRepository pref,
                          @NonNull FileSystemFacade fs, @NonNull SystemFacade systemFacade,
                          DownloadThreadImpl.OnBeforeFinishedCallback callback) {
        this.context = context.getApplicationContext();
        this.id = id;
        this.repo = repo;
        this.pref = pref;
        this.fs = fs;
        this.systemFacade = systemFacade;
        this.callback = callback;
    }

    @Override public void requestStop() {
        stopRequested = true;
        DownloadThread current = delegate;
        if (current != null) current.requestStop();
    }

    @Override public void requestPause() {
        pauseRequested = true;
        DownloadThread current = delegate;
        if (current != null) current.requestPause();
    }

    @Override public boolean isRunning() { return running; }

    @Override public DownloadResult call() {
        running = true;
        try {
            DownloadInfo info = repo.getInfoById(id);
            if (info == null) return new DownloadResult(id, DownloadResult.Status.STOPPED);
            if (info.downloadEngine == DownloadInfo.ENGINE_ARIA2) {
                delegate = new Aria2DownloadThread(context, id, repo, pref, fs, callback);
            } else {
                delegate = new DownloadThreadImpl(id, repo, pref, fs, systemFacade, callback);
            }
            if (pauseRequested) delegate.requestPause();
            if (stopRequested) delegate.requestStop();
            return delegate.call();
        } catch (Throwable e) {
            Log.e(TAG, "Unable to start download backend for " + id, e);
            DownloadInfo info = repo.getInfoById(id);
            if (info != null) {
                info.statusCode = StatusCode.STATUS_UNKNOWN_ERROR;
                info.statusMsg = e.getMessage();
                repo.updateInfo(info, false, false);
            }
            return new DownloadResult(id, DownloadResult.Status.FINISHED);
        } finally {
            running = false;
        }
    }
}
