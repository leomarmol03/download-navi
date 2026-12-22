/*
 * Copyright (C) 2018-2022 Tachibana General Laboratories, LLC
 * Copyright (C) 2018-2022 Yaroslav Pronin <proninyaroslav@mail.ru>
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
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import com.tachibana.downloader.R;
import com.tachibana.downloader.core.DownloadNotifier;
import com.tachibana.downloader.core.archive.ArchiveExtractor;
import com.tachibana.downloader.core.aria2.Aria2Binary;
import com.tachibana.downloader.core.aria2.Aria2Daemon;
import com.tachibana.downloader.core.exception.UnknownArchiveFormatException;
import com.tachibana.downloader.core.RepositoryHelper;
import com.tachibana.downloader.core.exception.FileAlreadyExistsException;
import com.tachibana.downloader.core.log.AppLog;
import com.tachibana.downloader.core.model.data.StatusCode;
import com.tachibana.downloader.core.model.data.entity.DownloadInfo;
import com.tachibana.downloader.core.settings.SettingsRepository;
import com.tachibana.downloader.core.storage.DataRepository;
import com.tachibana.downloader.core.telegram.TelegramClient;
import com.tachibana.downloader.core.system.FileDescriptorWrapper;
import com.tachibana.downloader.core.system.FileSystemFacade;
import com.tachibana.downloader.core.system.SystemFacade;
import com.tachibana.downloader.core.system.SystemFacadeHelper;
import com.tachibana.downloader.core.utils.DigestUtils;
import com.tachibana.downloader.core.utils.MimeTypeUtils;
import com.tachibana.downloader.core.utils.Utils;
import com.tachibana.downloader.receiver.ConnectionReceiver;
import com.tachibana.downloader.receiver.PowerReceiver;
import com.tachibana.downloader.service.DeleteDownloadsWorker;
import com.tachibana.downloader.service.DownloadService;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

import io.reactivex.Observable;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.CompositeDisposable;
import io.reactivex.functions.Consumer;
import io.reactivex.schedulers.Schedulers;

public class DownloadEngine {
    @SuppressWarnings("unused")
    private static final String TAG = DownloadEngine.class.getSimpleName();

    private final Context appContext;
    private final DataRepository repo;
    private final SettingsRepository pref;
    private final FileSystemFacade fs;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final HashMap<UUID, DownloadThread> activeDownloads = new HashMap<>();
    private final Set<UUID> startingDownloads = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<DownloadEngineListener> listeners = new ConcurrentLinkedQueue<>();
    private final HashMap<UUID, ChangeableParams> duringChange = new HashMap<>();
    private final DownloadQueue queue = new DownloadQueue();
    private DownloadNotifier notifier;

    private final PowerReceiver powerReceiver = new PowerReceiver();
    private final ConnectionReceiver connectionReceiver = new ConnectionReceiver();

    private static volatile DownloadEngine INSTANCE;

    public static DownloadEngine getInstance(@NonNull Context appContext) {
        if (INSTANCE == null) {
            synchronized (DownloadEngine.class) {
                if (INSTANCE == null)
                    INSTANCE = new DownloadEngine(appContext);
            }
        }

        return INSTANCE;
    }

    private DownloadEngine(Context appContext) {
        this.appContext = appContext;
        repo = RepositoryHelper.getDataRepository(appContext);
        pref = RepositoryHelper.getSettingsRepository(appContext);
        fs = SystemFacadeHelper.getFileSystemFacade(appContext);
        notifier = DownloadNotifier.getInstance(appContext);

        switchConnectionReceiver();
        switchPowerReceiver();

        disposables.add(pref.observeSettingsChanged()
                .subscribe(this::handleSettingsChanged));
    }

    public void addListener(DownloadEngineListener listener) {
        listeners.add(listener);
    }

    public void removeListener(DownloadEngineListener listener) {
        listeners.remove(listener);
    }

    public void runDownload(@NonNull DownloadInfo info) {
        DownloadScheduler.run(appContext, info);
    }

    public void runDownload(@NonNull UUID id) {
        DownloadScheduler.run(appContext, id);
    }

    public void reschedulePendingDownloads() {
        DownloadScheduler.rescheduleAll(appContext);
    }

    /*
     * Exclude pending downloads
     */

    public void rescheduleDownloads() {
        if (checkStopDownloads())
            stopDownloads();
        else
            resumeDownloads(true);
    }

    public void pauseResumeDownload(@NonNull UUID id) {
        disposables.add(repo.getInfoByIdSingle(id)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .filter((info) -> info != null)
                .subscribe((info) -> {
                            AppLog.i(TAG, "pauseResume id=" + id + " status=" + info.statusCode +
                                    " active=" + (activeDownloads.get(id) != null));
                            if (StatusCode.isStatusStoppedOrPaused(info.statusCode)) {
                                AppLog.i(TAG, "resume requested id=" + id);
                                runDownload(info);
                            } else {
                                DownloadThread task = activeDownloads.get(id);
                                if (task != null && !duringChange.containsKey(id)) {
                                    AppLog.i(TAG, "pause active id=" + id);
                                    task.requestPause();
                                } else if (!duringChange.containsKey(id)) {
                                    AppLog.i(TAG, "pause queued id=" + id);
                                    DownloadScheduler.undone(appContext, info);
                                    queue.remove(id);
                                    info.statusCode = StatusCode.STATUS_PAUSED;
                                    info.statusMsg = appContext.getString(R.string.pause);
                                    disposables.add(Observable.fromCallable(() -> {
                                        repo.updateInfo(info, false, false);
                                        return true;
                                    }).subscribeOn(Schedulers.io()).subscribe());
                                }
                            }
                        },
                        (Throwable t) -> {
                            Log.e(TAG, "Getting info " + id + " error: " +
                                    Log.getStackTraceString(t));
                            if (checkNoDownloads())
                                notifyListeners(DownloadEngineListener::onDownloadsCompleted);
                        })
        );
    }

    public void resumeIfError(@NonNull UUID id) {
        disposables.add(repo.getInfoByIdSingle(id)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .filter((info) -> info != null)
                .subscribe((info) -> {
                            if (StatusCode.isStatusError(info.statusCode))
                                runDownload(info);
                        },
                        (Throwable t) -> {
                            Log.e(TAG, "Getting info " + id + " error: " +
                                    Log.getStackTraceString(t));
                            if (checkNoDownloads())
                                notifyListeners(DownloadEngineListener::onDownloadsCompleted);
                        })
        );
    }

    public synchronized void pauseAllDownloads() {
        for (Map.Entry<UUID, DownloadThread> entry : activeDownloads.entrySet()) {
            if (duringChange.containsKey(entry.getKey()))
                continue;
            DownloadThread task = entry.getValue();
            if (task == null)
                continue;
            task.requestPause();
        }
    }

    public void resumeDownloads(boolean ignorePaused) {
        DownloadScheduler.runAll(appContext, ignorePaused);
    }

    public void restoreDownloads() {
        DownloadScheduler.restoreDownloads(appContext);
    }

    public synchronized void stopDownloads() {
        for (Map.Entry<UUID, DownloadThread> entry : activeDownloads.entrySet()) {
            if (duringChange.containsKey(entry.getKey()))
                continue;
            DownloadThread task = entry.getValue();
            if (task != null)
                task.requestStop();
        }
    }

    public void deleteDownloads(boolean withFile, @NonNull UUID... idList) {
        String[] strIdList = new String[idList.length];
        for (int i = 0; i < idList.length; i++) {
            if (idList[i] != null)
                strIdList[i] = idList[i].toString();
        }

        runDeleteDownloadsWorker(strIdList, withFile);
    }

    public void deleteDownloads(boolean withFile, @NonNull DownloadInfo... infoList) {
        String[] strIdList = new String[infoList.length];
        for (int i = 0; i < infoList.length; i++) {
            if (infoList[i] != null)
                strIdList[i] = infoList[i].id.toString();
        }

        runDeleteDownloadsWorker(strIdList, withFile);
    }

    public boolean hasActiveDownloads() {
        return !activeDownloads.isEmpty();
    }

    public void changeParams(@NonNull UUID id,
                             @NonNull ChangeableParams params) {
        Intent i = new Intent(appContext, DownloadService.class);
        i.setAction(DownloadService.ACTION_CHANGE_PARAMS);
        i.putExtra(DownloadService.TAG_DOWNLOAD_ID, id);
        i.putExtra(DownloadService.TAG_PARAMS, params);

        appContext.startService(i);
    }

    private boolean verifyChecksum(DownloadInfo info) {
        if (doVerifyChecksum(info)) {
            info.statusCode = StatusCode.STATUS_SUCCESS;
            info.statusMsg = null;
        } else {
            info.statusCode = StatusCode.STATUS_CHECKSUM_ERROR;
            info.statusMsg = appContext.getString(R.string.error_verify_checksum);
        }
        return info.statusCode == StatusCode.STATUS_SUCCESS;
    }

    private boolean doVerifyChecksum(DownloadInfo info) {
        if (TextUtils.isEmpty(info.checksum)) {
            return true;
        }
        String hash;
        try {
            if (DigestUtils.isMd5Hash(info.checksum)) {
                hash = calcHashSum(info, false);

            } else if (DigestUtils.isSha256Hash(info.checksum)) {
                hash = calcHashSum(info, true);

            } else {
                throw new IllegalArgumentException("Unknown checksum type:" + info.checksum);
            }
        } catch (IOException e) {
            return false;
        }
        return (hash != null && hash.equalsIgnoreCase(info.checksum));
    }

    private String calcHashSum(DownloadInfo info, boolean sha256Hash) throws IOException {
        Uri filePath = fs.getFileUri(info.dirPath, info.fileName);
        if (filePath == null)
            return null;

        try (FileDescriptorWrapper w = fs.getFD(filePath)) {
            FileDescriptor outFd = w.open("r");
            try (FileInputStream is = new FileInputStream(outFd)) {
                return (sha256Hash ? DigestUtils.makeSha256Hash(is) : DigestUtils.makeMd5Hash(is));
            }
        }
    }

    /*
     * Do not call directly
     */

    public synchronized void doRunDownload(@NonNull UUID id) {
        if (duringChange.containsKey(id))
            return;

        if (isMaxActiveDownloads()) {
            AppLog.i(TAG, "queue id=" + id + " (max active reached)");
            queue.push(id);
            return;
        }

        DownloadThread task = activeDownloads.get(id);
        if (task != null && task.isRunning())
            return;
        if (!startingDownloads.add(id))
            return;

        AppLog.i(TAG, "start id=" + id);
        disposables.add(repo.getInfoByIdSingle(id)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(info -> {
                    synchronized (DownloadEngine.this) {
                        startingDownloads.remove(id);
                        DownloadThread existing = activeDownloads.get(id);
                        if (existing != null && existing.isRunning())
                            return;

                        DownloadThread newTask = (info != null &&
                                info.engine == DownloadInfo.ENGINE_TELEGRAM) ?
                                new TelegramDownloadThread(appContext, id, repo, pref, fs,
                                        this::onBeforeFinished) :
                                new Aria2DownloadThread(appContext, id, repo, pref, fs,
                                        this::onBeforeFinished);
                        activeDownloads.put(id, newTask);
                        disposables.add(Observable.fromCallable(newTask)
                                .subscribeOn(Schedulers.io())
                                .filter((result) -> result != null)
                                .observeOn(AndroidSchedulers.mainThread())
                                .subscribe((result) -> onDownloadCompleted(result.infoId),
                                        (Throwable t) -> handleDownloadError(id, t)
                                )
                        );
                    }
                }, (Throwable t) -> {
                    startingDownloads.remove(id);
                    handleDownloadError(id, t);
                })
        );
    }

    /*
     * Do not call directly
     */

    public synchronized void doDeleteDownload(@NonNull DownloadInfo info, boolean withFile) {
        if (duringChange.containsKey(info.id))
            return;

        DownloadScheduler.undone(appContext, info);

        DownloadThread task = activeDownloads.get(info.id);
        if (task != null)
            task.requestStop();
        else
            cleanupDownload(info);

        repo.deleteInfo(info, withFile);

        if (task == null && checkNoDownloads())
            notifyListeners(DownloadEngineListener::onDownloadsCompleted);
    }

    private void cleanupDownload(@NonNull DownloadInfo info)
    {
        if (info.engine == DownloadInfo.ENGINE_TELEGRAM) {
            TelegramClient.getInstance(appContext).cancelDownloadFile(info.telegramFileId);
            TelegramClient.getInstance(appContext).deleteFile(info.telegramFileId);
        } else {
            cleanupAria2(info.id);
        }
    }

    private void cleanupAria2(@NonNull UUID id)
    {
        try {
            Aria2Daemon.getInstance(appContext).removeGid(id);
            File tmp = new File(Aria2Binary.getTempRoot(appContext), id.toString());
            File[] files = tmp.listFiles();
            if (files != null) {
                for (File f : files)
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        } catch (Throwable e) {
            Log.w(TAG, "Unable to clean aria2 temp files: " + e.getMessage());
        }
    }

    private void runDeleteDownloadsWorker(String[] idList, boolean withFile) {
        Data data = new Data.Builder()
                .putStringArray(DeleteDownloadsWorker.TAG_ID_LIST, idList)
                .putBoolean(DeleteDownloadsWorker.TAG_WITH_FILE, withFile)
                .build();
        OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(DeleteDownloadsWorker.class)
                .setInputData(data)
                .build();
        WorkManager.getInstance(appContext).enqueue(work);
    }

    /*
     * Do not call directly
     */

    public synchronized void doChangeParams(@NonNull UUID id,
                                            @NonNull ChangeableParams params) {
        if (duringChange.containsKey(id))
            return;

        duringChange.put(id, params);
        notifyListeners((listener) -> listener.onApplyingParams(id));

        DownloadThread task = activeDownloads.get(id);
        if (task != null && task.isRunning())
            task.requestStop();
        else
            applyParams(id, params, false);
    }

    private void applyParams(UUID id, ChangeableParams params, boolean runAfter) {
        cleanupAria2(id);
        disposables.add(repo.getInfoByIdSingle(id)
                .subscribeOn(Schedulers.io())
                .subscribe((info) -> {
                            Throwable[] err = new Throwable[1];
                            boolean urlChanged = false;
                            try {
                                if (info == null)
                                    throw new NullPointerException();
                                urlChanged = doApplyParams(info, params);

                            } catch (Throwable e) {
                                err[0] = e;
                            } finally {
                                duringChange.remove(id);
                                String name = (info == null ? null : info.fileName);
                                notifyListeners((listener) -> listener.onParamsApplied(id, name, err[0]));
                                if (runAfter || urlChanged)
                                    runDownload(id);
                            }
                        },
                        (Throwable t) -> {
                            Log.e(TAG, "Getting info " + id + " error: " +
                                    Log.getStackTraceString(t));
                            duringChange.remove(id);
                            notifyListeners((listener) -> listener.onParamsApplied(id, null, t));
                            if (checkNoDownloads()) {
                                notifyListeners(DownloadEngineListener::onDownloadsCompleted);
                            }
                        }
                )
        );
    }

    private boolean doApplyParams(DownloadInfo info, ChangeableParams params) throws IOException, FileAlreadyExistsException {
        boolean changed = false;
        if (params.url != null) {
            changed = true;
            info.url = params.url;
        }
        if (params.description != null) {
            changed = true;
            info.description = params.description;
        }
        if (params.unmeteredConnectionsOnly != null) {
            changed = true;
            info.unmeteredConnectionsOnly = params.unmeteredConnectionsOnly;
        }
        if (params.retry != null) {
            changed = true;
            info.retry = params.retry;
        }
        if (params.checksum != null) {
            changed = true;
            info.checksum = params.checksum;
        }

        boolean nameChanged = params.fileName != null;
        boolean dirChanged = params.dirPath != null;
        boolean urlChanged = params.url != null;
        boolean checksumChanged = params.checksum != null;
        if (checksumChanged) {
            if (doVerifyChecksum(info)) {
                info.statusCode = StatusCode.STATUS_SUCCESS;
                info.statusMsg = null;
            } else {
                info.statusCode = StatusCode.STATUS_CHECKSUM_ERROR;
                info.statusMsg = appContext.getString(R.string.error_verify_checksum);
            }
        }
        if (nameChanged || dirChanged) {
            changed = true;
            fs.moveFile(info.dirPath, info.fileName,
                    (dirChanged ? params.dirPath : info.dirPath),
                    (nameChanged ? params.fileName : info.fileName),
                    true);
            if (nameChanged)
                info.fileName = params.fileName;
            if (dirChanged)
                info.dirPath = params.dirPath;
        }

        if (changed)
            repo.updateInfo(info, true, false);

        return urlChanged;
    }

    private interface CallListener {
        void apply(DownloadEngineListener listener);
    }

    private void notifyListeners(@NonNull CallListener l) {
        for (DownloadEngineListener listener : listeners) {
            if (listener != null)
                l.apply(listener);
        }
    }

    private boolean checkNoDownloads() {
        return activeDownloads.isEmpty();
    }

    private void onDownloadCompleted(UUID infoId) {
        AppLog.i(TAG, "completed id=" + infoId);
        handleStatusCode(infoId);
        activeDownloads.remove(infoId);
        scheduleWaitingDownload();

        var params = duringChange.get(infoId);
        if (params == null) {
            if (checkNoDownloads()) {
                notifyListeners(DownloadEngineListener::onDownloadsCompleted);
            }
        } else {
            applyParams(infoId, params, true);
        }
    }

    private void handleStatusCode(UUID infoId) {
        getInfoByIdSingle(infoId, (info) -> {
            switch (info.statusCode) {
                case StatusCode.STATUS_WAITING_TO_RETRY:
                case StatusCode.STATUS_WAITING_FOR_NETWORK:
                    runDownload(info);
                    break;
                case HttpURLConnection.HTTP_UNAUTHORIZED:
                    /* TODO: request authorization from user */
                    break;
                case HttpURLConnection.HTTP_PROXY_AUTH:
                    /* TODO: proxy support */
                    break;
            }
        });
    }

    private void handleDownloadError(UUID id, Throwable t) {
        Log.e(TAG, "An error occurred while downloading", t);

        onDownloadCompleted(id);

        if (t instanceof MoveFileAlreadyExistsException) {
            getInfoByIdSingle(id, (info) ->
                    notifier.makeMoveErrorAlreadyExistsNotify(id, info.fileName));
        } else if (t instanceof MoveException) {
            getInfoByIdSingle(id, (info) -> notifier.makeMoveErrorNotify(id, info.fileName));
        } else if (t instanceof UncompressArchiveFormatException) {
            getInfoByIdSingle(id, (info) ->
                    notifier.makeUncompressArchiveUnknownTypeNotify(id, info.fileName));
        }  else if (t instanceof UncompressArchiveException) {
            getInfoByIdSingle(id, (info) ->
                    notifier.makeUncompressArchiveErrorNotify(id, info.fileName));
        }
    }

    private void getInfoByIdSingle(UUID id, Consumer<DownloadInfo> onSuccess) {
        disposables.add(repo.getInfoByIdSingle(id)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .filter((info) -> info != null)
                .subscribe(onSuccess,
                        (Throwable t) -> Log.e(TAG, "Getting info " + id + " error", t))
        );
    }

    @NonNull
    private DownloadInfo onBeforeFinished(DownloadInfo info) throws MoveException, UncompressArchiveException {
        var newInfo = new DownloadInfo(info);
        var verified = true;
        if (!TextUtils.isEmpty(info.checksum)) {
            verified = verifyChecksum(newInfo);
        }
        if (verified) {
            checkMoveAfterDownload(newInfo);
            checkUncompressArchive(newInfo);
        }
        return newInfo;
    }

    private void checkMoveAfterDownload(DownloadInfo info) throws MoveException {
        if (!pref.moveAfterDownload()) {
            return;
        }
        var movePath = Uri.parse(pref.moveAfterDownloadIn());
        if (movePath == null) {
            return;
        }
        try {
            fs.moveFile(info.dirPath, info.fileName, movePath, info.fileName, true);
        } catch (IOException e) {
            throw new MoveException(e);
        } catch (FileAlreadyExistsException e) {
            throw new MoveFileAlreadyExistsException(e);
        }
        info.dirPath = movePath;
    }

    private void checkUncompressArchive(DownloadInfo info) throws UncompressArchiveException {
        if (!info.uncompressArchive || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        var fileCategory = MimeTypeUtils.getCategory(info.mimeType);
        var isPossiblyArchive = fileCategory == MimeTypeUtils.Category.ARCHIVE
                || "application/octet-stream".equals(info.mimeType);
        if (!isPossiblyArchive) {
            return;
        }
        var path = fs.getFileUri(info.dirPath, info.fileName);
        if (path == null) {
            return;
        }
        try (var w = fs.getFD(path)) {
            var inFd = w.open("r");
            try (var is = new FileInputStream(inFd)) {
                new ArchiveExtractor(fs, is, info.fileName, info.mimeType)
                        .uncompress(info.dirPath, true);
            } catch (UnknownArchiveFormatException e) {
                throw new UncompressArchiveFormatException(e);
            }
            try {
                fs.deleteFile(path);
            } catch (FileNotFoundException e) {
                Log.e(TAG, "Unable to delete archive file", e);
            }
        } catch (IOException e) {
            throw new UncompressArchiveException(e);
        }
    }

    private boolean isMaxActiveDownloads() {
        return activeDownloads.size() + startingDownloads.size() >= pref.maxActiveDownloads();
    }

    private void scheduleWaitingDownload() {
        if (isMaxActiveDownloads())
            return;

        UUID id = queue.pop();
        if (id == null)
            return;

        runDownload(id);
    }

    private void handleSettingsChanged(String key) {
        boolean reschedule = false;

        if (key.equals(appContext.getString(R.string.pref_key_umnetered_connections_only)) ||
                key.equals(appContext.getString(R.string.pref_key_enable_roaming))) {
            reschedule = true;
            switchConnectionReceiver();

        } else if (key.equals(appContext.getString(R.string.pref_key_download_only_when_charging)) ||
                key.equals(appContext.getString(R.string.pref_key_battery_control))) {
            reschedule = true;
            switchPowerReceiver();

        } else if (key.equals(appContext.getString(R.string.pref_key_custom_battery_control))) {
            switchPowerReceiver();
        }

        if (key.equals(appContext.getString(R.string.pref_key_max_active_downloads)) ||
                key.equals(appContext.getString(R.string.pref_key_speed_limit)) ||
                key.equals(appContext.getString(R.string.pref_key_aria2_split)) ||
                key.equals(appContext.getString(R.string.pref_key_aria2_max_connection_per_server)) ||
                key.equals(appContext.getString(R.string.pref_key_aria2_min_split_size)) ||
                key.equals(appContext.getString(R.string.pref_key_aria2_file_allocation))) {
            Schedulers.io().scheduleDirect(() ->
                    Aria2Daemon.getInstance(appContext).applyGlobalOptions(pref));
        }

        if (reschedule) {
            reschedulePendingDownloads();
            rescheduleDownloads();
        }
    }

    private void switchPowerReceiver() {
        boolean batteryControl = pref.batteryControl();
        boolean customBatteryControl = pref.customBatteryControl();
        boolean onlyCharging = pref.onlyCharging();

        try {
            appContext.unregisterReceiver(powerReceiver);

        } catch (IllegalArgumentException e) {
            /* Ignore non-registered receiver */
        }
        if (customBatteryControl) {
            appContext.registerReceiver(powerReceiver, PowerReceiver.getCustomFilter());
            /* Custom receiver doesn't send sticky intent, reschedule manually */
            rescheduleDownloads();
        } else if (batteryControl || onlyCharging) {
            appContext.registerReceiver(powerReceiver, PowerReceiver.getFilter());
        }
    }

    private void switchConnectionReceiver() {
        boolean unmeteredOnly = pref.unmeteredConnectionsOnly();
        boolean roaming = pref.enableRoaming();

        try {
            appContext.unregisterReceiver(connectionReceiver);

        } catch (IllegalArgumentException e) {
            /* Ignore non-registered receiver */
        }
        if (unmeteredOnly || roaming)
            appContext.registerReceiver(connectionReceiver, ConnectionReceiver.getFilter());
    }

    private boolean checkStopDownloads() {
        boolean batteryControl = pref.batteryControl();
        boolean customBatteryControl = pref.customBatteryControl();
        int customBatteryControlValue = pref.customBatteryControlValue();
        boolean onlyCharging = pref.onlyCharging();
        boolean unmeteredOnly = pref.unmeteredConnectionsOnly();
        boolean roaming = pref.enableRoaming();

        SystemFacade systemFacade = SystemFacadeHelper.getSystemFacade(appContext);

        boolean stop = false;
        if (roaming)
            stop = Utils.isRoaming(systemFacade);
        if (unmeteredOnly)
            stop = Utils.isMetered(systemFacade);
        if (onlyCharging)
            stop |= !Utils.isBatteryCharging(appContext);
        if (customBatteryControl)
            stop |= Utils.isBatteryBelowThreshold(appContext, customBatteryControlValue);
        else if (batteryControl)
            stop |= Utils.isBatteryLow(appContext);

        return stop;
    }
}

class UncompressArchiveException extends Exception {
    UncompressArchiveException(Throwable cause) {
        super(cause);
    }
}

class UncompressArchiveFormatException extends UncompressArchiveException {
    UncompressArchiveFormatException(Throwable cause) {
        super(cause);
    }
}

class MoveException extends Exception {
    MoveException(Throwable cause) {
        super(cause);
    }
}

class MoveFileAlreadyExistsException extends MoveException {
    MoveFileAlreadyExistsException(Throwable cause) {
        super(cause);
    }
}