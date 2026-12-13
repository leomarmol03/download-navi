/*
 * Copyright (C) 2026 Download Navi contributors
 *
 * This file is part of Download Navi and is distributed under GPL-3.0-or-later.
 */
package com.tachibana.downloader.core.model;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;

import com.tachibana.downloader.core.model.data.DownloadResult;
import com.tachibana.downloader.core.model.data.StatusCode;
import com.tachibana.downloader.core.model.data.entity.DownloadInfo;
import com.tachibana.downloader.core.model.data.entity.DownloadPiece;
import com.tachibana.downloader.core.model.data.entity.Header;
import com.tachibana.downloader.core.settings.SettingsRepository;
import com.tachibana.downloader.core.storage.DataRepository;
import com.tachibana.downloader.core.system.FileSystemFacade;
import com.tachibana.downloader.core.utils.DigestUtils;
import com.tachibana.downloader.R;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs the bundled aria2 executable for one download. Files are written to a temporary name and
 * only published after aria2 exits successfully and the resulting length has been checked. SAF
 * destinations are written through the app's persisted document-tree grant after completion.
 */
final class Aria2DownloadThread implements DownloadThread {
    private static final String TAG = "Aria2DownloadThread";
    private final Context context;
    private final UUID id;
    private final DataRepository repo;
    private final SettingsRepository settings;
    private final FileSystemFacade fs;
    private final DownloadThreadImpl.OnBeforeFinishedCallback onBeforeFinished;
    private final AtomicBoolean pauseRequested = new AtomicBoolean(false);
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private volatile Process process;
    private volatile boolean running;

    Aria2DownloadThread(@NonNull Context context, @NonNull UUID id,
                        @NonNull DataRepository repo, @NonNull SettingsRepository settings,
                        @NonNull FileSystemFacade fs,
                        DownloadThreadImpl.OnBeforeFinishedCallback onBeforeFinished) {
        this.context = context.getApplicationContext();
        this.id = id;
        this.repo = repo;
        this.settings = settings;
        this.fs = fs;
        this.onBeforeFinished = onBeforeFinished;
    }

    @Override
    public void requestPause() {
        pauseRequested.set(true);
        stopProcess();
    }

    @Override
    public void requestStop() {
        stopRequested.set(true);
        stopProcess();
    }

    @Override
    public boolean isRunning() { return running; }

    private void stopProcess() {
        Process active = process;
        if (active != null) {
            active.destroy();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    if (active.isAlive()) active.destroyForcibly();
                } catch (NoSuchMethodError ignored) { }
            }
        }
    }

    @NonNull
    @Override
    public DownloadResult call() {
        running = true;
        DownloadInfo info = null;
        DownloadResult.Status resultStatus = DownloadResult.Status.FINISHED;
        File workDir = null;
        File stagedFile = null;
        File logFile = null;
        DownloadPiece progressPiece = null;
        Thread progressThread = null;
        Thread outputThread = null;
        try {
            info = repo.getInfoById(id);
            if (info == null) return new DownloadResult(id, DownloadResult.Status.STOPPED);
            if (info.statusCode == StatusCode.STATUS_SUCCESS)
                return new DownloadResult(id, DownloadResult.Status.FINISHED);

            if (Build.VERSION.SDK_INT < 24) {
                info.statusCode = StatusCode.STATUS_UNKNOWN_ERROR;
                info.statusMsg = "Bundled aria2 requires Android 7.0 or newer";
                return new DownloadResult(id, DownloadResult.Status.FINISHED);
            }

            File executable = Aria2BinaryManager.getExecutable(context);
            if (!executable.isFile() || !executable.canExecute()) {
                info.statusCode = StatusCode.STATUS_UNKNOWN_ERROR;
                info.statusMsg = "Bundled aria2 executable is missing for this ABI";
                return new DownloadResult(id, DownloadResult.Status.FINISHED);
            }

            boolean safDestination = !"file".equalsIgnoreCase(info.dirPath.getScheme());
            if (safDestination) {
                workDir = new File(new File(context.getCacheDir(), "aria2"), id.toString());
            } else {
                String path = info.dirPath.getPath();
                if (TextUtils.isEmpty(path)) throw new IOException("Download path is empty");
                workDir = new File(path);
            }
            if (!workDir.exists() && !workDir.mkdirs())
                throw new IOException("Unable to prepare aria2 working directory");

            stagedFile = new File(workDir, "." + info.fileName + "." + id + ".part");
            logFile = new File(workDir, "." + id + ".aria2.log");
            info.setNumPieces(1);
            info.statusCode = StatusCode.STATUS_RUNNING;
            info.statusMsg = null;
            info.lastModify = System.currentTimeMillis();
            repo.updateInfo(info, false, true);

            List<String> command = buildCommand(executable, info, workDir, stagedFile);
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectErrorStream(true);
            process = builder.start();
            if (pauseRequested.get() || stopRequested.get()) process.destroy();
            final Process outputProcess = process;
            final File outputLog = logFile;
            outputThread = new Thread(() -> drainOutput(outputProcess, outputLog), "aria2-log-" + id);
            outputThread.setDaemon(true);
            outputThread.start();

            progressPiece = repo.getPiece(0, info.id);
            if (progressPiece == null) {
                progressPiece = new DownloadPiece(info.id, 0, info.totalBytes, 0);
                progressPiece.statusCode = StatusCode.STATUS_RUNNING;
            }
            final DownloadPiece observedPiece = progressPiece;
            final File observedFile = stagedFile;
            final DownloadInfo observedInfo = info;
            progressThread = new Thread(() -> observeProgress(observedInfo, observedPiece, observedFile),
                    "aria2-progress-" + id);
            progressThread.setDaemon(true);
            progressThread.start();

            int exitCode = process.waitFor();
            if (outputThread != null) outputThread.join(1000);
            if (pauseRequested.get()) {
                info.statusCode = StatusCode.STATUS_PAUSED;
                info.statusMsg = "Paused";
                resultStatus = DownloadResult.Status.PAUSED;
                progressPiece.statusCode = StatusCode.STATUS_PAUSED;
            } else if (stopRequested.get() || Thread.currentThread().isInterrupted()) {
                info.statusCode = StatusCode.STATUS_STOPPED;
                info.statusMsg = "Stopped";
                resultStatus = DownloadResult.Status.STOPPED;
                progressPiece.statusCode = StatusCode.STATUS_STOPPED;
            } else if (exitCode != 0) {
                markFailure(info, readTail(logFile));
                progressPiece.statusCode = info.statusCode;
                progressPiece.statusMsg = info.statusMsg;
            } else {
                long completed = stagedFile.isFile() ? stagedFile.length() : 0;
                if (completed == 0 || (info.totalBytes > 0 && completed != info.totalBytes))
                    throw new IOException("aria2 output length did not match the expected size");
                if (!verifyChecksum(stagedFile, info.checksum)) {
                    info.statusCode = StatusCode.STATUS_CHECKSUM_ERROR;
                    info.statusMsg = context.getString(R.string.error_verify_checksum);
                } else {
                    publishResult(info, stagedFile, workDir, safDestination);
                    if (onBeforeFinished != null)
                        info = onBeforeFinished.onBeforeFinished(info);
                    else
                        info.statusCode = StatusCode.STATUS_SUCCESS;
                }
                progressPiece.curBytes = completed;
                progressPiece.speed = 0;
                progressPiece.statusCode = info.statusCode;
                progressPiece.statusMsg = info.statusMsg;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (info != null) {
                info.statusCode = pauseRequested.get() ? StatusCode.STATUS_PAUSED : StatusCode.STATUS_STOPPED;
                info.statusMsg = pauseRequested.get() ? "Paused" : "Stopped";
            }
            resultStatus = pauseRequested.get() ? DownloadResult.Status.PAUSED : DownloadResult.Status.STOPPED;
        } catch (Throwable t) {
            Log.e(TAG, "aria2 download failed: " + id, t);
            if (info != null) {
                markFailure(info, t.getMessage());
                if (progressPiece != null) {
                    progressPiece.statusCode = info.statusCode;
                    progressPiece.statusMsg = info.statusMsg;
                }
            }
        } finally {
            Process active = process;
            if (active != null) active.destroy();
            process = null;
            if (progressThread != null) {
                progressThread.interrupt();
                try { progressThread.join(1500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            if (outputThread != null && outputThread.isAlive()) {
                outputThread.interrupt();
                try { outputThread.join(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            if (info != null) {
                info.lastModify = System.currentTimeMillis();
                try { repo.updateInfo(info, false, false); } catch (Exception e) { Log.e(TAG, "Unable to save aria2 state", e); }
            }
            if (progressPiece != null) {
                try { repo.updatePiece(progressPiece); } catch (Exception e) { Log.e(TAG, "Unable to save aria2 progress", e); }
            }
            if (logFile != null) logFile.delete();
            if (info != null && info.statusCode == StatusCode.STATUS_SUCCESS && stagedFile != null) {
                File controlFile = new File(stagedFile.getAbsolutePath() + ".aria2");
                controlFile.delete();
            }
            running = false;
        }
        return new DownloadResult(id, resultStatus);
    }

    private List<String> buildCommand(File executable, DownloadInfo info, File workDir, File output) {
        ArrayList<String> args = new ArrayList<>();
        args.add(executable.getAbsolutePath());
        add(args, "--continue=true");
        add(args, "--allow-overwrite=true");
        add(args, "--auto-file-renaming=false");
        add(args, "--check-integrity=true");
        add(args, "--file-allocation=none");
        add(args, "--max-tries=" + Math.max(1, settings.maxDownloadRetries()));
        add(args, "--retry-wait=5");
        add(args, "--connect-timeout=15");
        add(args, "--timeout=30");
        add(args, "--summary-interval=0");
        add(args, "--console-log-level=warn");
        add(args, "--log-level=warn");
        add(args, "--split=" + Math.max(1, Math.min(16, info.aria2Connections)));
        add(args, "--max-connection-per-server=" + Math.max(1, Math.min(16, info.aria2Connections)));
        add(args, "--min-split-size=1M");
        if (info.aria2MaxSpeedKib > 0) add(args, "--max-download-limit=" + info.aria2MaxSpeedKib + "K");
        File caBundle = makeAndroidCaBundle();
        if (caBundle != null) add(args, "--ca-certificate=" + caBundle.getAbsolutePath());
        add(args, "--dir=" + workDir.getAbsolutePath());
        add(args, "--out=" + output.getName());
        for (Header header : repo.getHeadersById(info.id)) {
            if (header.name == null || header.value == null || header.value.isEmpty()) continue;
            String name = header.name.trim();
            String lowerName = name.toLowerCase(java.util.Locale.ROOT);
            if (name.isEmpty() || name.indexOf('\r') >= 0 || name.indexOf('\n') >= 0 ||
                    header.value.indexOf('\r') >= 0 || header.value.indexOf('\n') >= 0 ||
                    "host".equals(lowerName) || "content-length".equals(lowerName) ||
                    "connection".equals(lowerName) || "transfer-encoding".equals(lowerName) ||
                    "user-agent".equals(lowerName) || "range".equals(lowerName)) continue;
            add(args, "--header=" + name + ": " + header.value);
        }
        if (!TextUtils.isEmpty(info.userAgent)) add(args, "--user-agent=" + info.userAgent);
        args.add(info.url);
        return args;
    }

    private static void add(List<String> args, String option) { args.add(option); }

    private static void drainOutput(Process process, File logFile) {
        try (InputStream in = process.getInputStream();
             OutputStream out = new BufferedOutputStream(new FileOutputStream(logFile))) {
            byte[] buffer = new byte[2048];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
        } catch (IOException ignored) { }
    }

    private File makeAndroidCaBundle() {
        File source = new File("/system/etc/security/cacerts");
        File target = new File(context.getCacheDir(), "aria2-android-cacerts.pem");
        if (target.isFile() && target.length() > 0) return target;
        File[] certificates = source.listFiles();
        if (certificates == null || certificates.length == 0) return null;
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
            byte[] buffer = new byte[8192];
            for (File certificate : certificates) {
                if (!certificate.isFile()) continue;
                try (InputStream in = new FileInputStream(certificate)) {
                    int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                    out.write('\n');
                }
            }
            out.flush();
            return target.length() > 0 ? target : null;
        } catch (IOException e) {
            target.delete();
            Log.w(TAG, "System CA bundle could not be prepared; aria2 will use its defaults", e);
            return null;
        }
    }

    private void observeProgress(DownloadInfo info, DownloadPiece piece, File file) {
        long previousBytes = file.isFile() ? file.length() : 0;
        long previousAt = System.currentTimeMillis();
        while (!Thread.currentThread().isInterrupted() && process != null) {
            try { Thread.sleep(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            long now = System.currentTimeMillis();
            long bytes = file.isFile() ? file.length() : 0;
            piece.curBytes = bytes;
            piece.size = info.totalBytes > 0 ? info.totalBytes : -1;
            piece.speed = Math.max(0, (bytes - previousBytes) * 1000 / Math.max(1, now - previousAt));
            piece.statusCode = StatusCode.STATUS_RUNNING;
            info.lastModify = now;
            try {
                repo.updatePiece(piece);
                repo.updateInfo(info, false, false);
            } catch (Exception e) { Log.w(TAG, "aria2 stats update skipped", e); }
            previousBytes = bytes;
            previousAt = now;
        }
    }

    private static boolean verifyChecksum(File file, String expected) {
        if (TextUtils.isEmpty(expected)) return true;
        try (FileInputStream input = new FileInputStream(file)) {
            String actual = DigestUtils.isMd5Hash(expected) ? DigestUtils.makeMd5Hash(input) :
                    DigestUtils.isSha256Hash(expected) ? DigestUtils.makeSha256Hash(input) : null;
            return actual != null && actual.equalsIgnoreCase(expected);
        } catch (IOException e) {
            return false;
        }
    }

    private void publishResult(DownloadInfo info, File stagedFile, File workDir, boolean safDestination) throws IOException {
        if (safDestination) {
            Uri destination = fs.createFile(info.dirPath, info.fileName, true);
            if (destination == null) throw new IOException("Unable to create selected destination");
            fs.copyFile(Uri.fromFile(stagedFile), destination, true);
            if (fs.getFileSize(destination) != stagedFile.length())
                throw new IOException("Copied file length verification failed");
            stagedFile.delete();
        } else {
            File destination = new File(info.dirPath.getPath(), info.fileName);
            if (!stagedFile.renameTo(destination)) {
                File publishTemp = new File(workDir, "." + id + ".publish");
                try (InputStream in = new FileInputStream(stagedFile);
                     OutputStream out = new BufferedOutputStream(new FileOutputStream(publishTemp))) {
                    fs.copy(in, out);
                    out.flush();
                }
                if (publishTemp.length() != stagedFile.length()) {
                    publishTemp.delete();
                    throw new IOException("Published file length verification failed");
                }
                if (!publishTemp.renameTo(destination)) {
                    if (destination.exists() && !destination.delete()) {
                        publishTemp.delete();
                        throw new IOException("Could not safely replace destination file");
                    }
                    if (!publishTemp.renameTo(destination))
                        throw new IOException("Could not publish verified aria2 output");
                }
                stagedFile.delete();
            }
        }
    }

    private void markFailure(DownloadInfo info, String message) {
        info.numFailed++;
        info.statusMsg = TextUtils.isEmpty(message) ? "aria2 failed" : message;
        if (info.retry && info.numFailed < settings.maxDownloadRetries()) {
            info.statusCode = StatusCode.STATUS_WAITING_TO_RETRY;
        } else {
            info.statusCode = StatusCode.STATUS_UNKNOWN_ERROR;
        }
    }

    private static String readTail(File file) {
        if (file == null || !file.isFile()) return "aria2 exited with an error";
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int)Math.min(file.length(), 2048)];
            int n = in.read(data);
            return n <= 0 ? "aria2 exited with an error" : new String(data, 0, n).trim();
        } catch (IOException e) {
            return "aria2 exited with an error";
        }
    }
}
