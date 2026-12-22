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

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tachibana.downloader.core.RepositoryHelper;
import com.tachibana.downloader.core.log.AppLog;
import com.tachibana.downloader.core.settings.SettingsRepository;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/*
 * Owns the single aria2c daemon used by the app (JSON-RPC on localhost).
 */
public final class Aria2Daemon
{
    private static final String TAG = Aria2Daemon.class.getSimpleName();

    private static volatile Aria2Daemon INSTANCE;

    private final Context appContext;
    private final Object lock = new Object();
    private final Map<UUID, String> gidMap = new ConcurrentHashMap<>();

    private Process process;
    private Aria2Client client;
    private int port;
    private String secret;
    private volatile String lastOutput;
    private volatile boolean running;

    private Aria2Daemon(@NonNull Context appContext)
    {
        this.appContext = appContext.getApplicationContext();
    }

    public static Aria2Daemon getInstance(@NonNull Context context)
    {
        if (INSTANCE == null) {
            synchronized (Aria2Daemon.class) {
                if (INSTANCE == null)
                    INSTANCE = new Aria2Daemon(context);
            }
        }
        return INSTANCE;
    }

    public boolean isAvailable()
    {
        return Aria2Binary.isAvailable(appContext);
    }

    @Nullable
    public String getGid(@NonNull UUID id)
    {
        return gidMap.get(id);
    }

    public void putGid(@NonNull UUID id, @NonNull String gid)
    {
        gidMap.put(id, gid);
    }

    public void removeGid(@NonNull UUID id)
    {
        gidMap.remove(id);
    }

    @NonNull
    public Aria2Client getClient() throws Exception
    {
        synchronized (lock) {
            if (running && client != null) {
                Exception last = null;
                for (int attempt = 0; attempt < 3; attempt++) {
                    try {
                        client.getVersion();
                        return client;
                    } catch (Exception e) {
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
                Log.w(TAG, "aria2 daemon is not responding, restarting: " + last.getMessage());
                AppLog.w(TAG, "daemon not responding, restarting: " + last.getMessage());
                stopLocked();
            }
            startLocked();
            return client;
        }
    }

    /*
     * Applies global options that can change while the daemon is running.
     */
    public void applyGlobalOptions(@NonNull SettingsRepository pref)
    {
        synchronized (lock) {
            if (!running || client == null)
                return;
            try {
                org.json.JSONObject opts = new org.json.JSONObject();
                opts.put("max-concurrent-downloads",
                        String.valueOf(Math.max(1, pref.maxActiveDownloads())));
                opts.put("max-overall-download-limit",
                        String.valueOf(pref.speedLimit() > 0 ? pref.speedLimit() * 1024L : 0));
                client.changeGlobalOption(opts);
            } catch (Exception e) {
                Log.w(TAG, "Unable to change aria2 global options: " + e.getMessage());
                AppLog.w(TAG, "global options failed: " + e.getMessage());
            }
        }
    }

    public void restart()
    {
        synchronized (lock) {
            stopLocked();
        }
        Aria2Binary.invalidate();
    }

    public void stop()
    {
        synchronized (lock) {
            stopLocked();
        }
    }

    private void stopLocked()
    {
        running = false;
        AppLog.i(TAG, "daemon stop");
        if (client != null) {
            try {
                client.shutdown();
            } catch (Exception e) {
                /* Ignore */
            }
        }
        if (process != null)
            process.destroy();
        process = null;
        client = null;
        gidMap.clear();
    }

    private void startLocked() throws Exception
    {
        File bin = Aria2Binary.ensureBinary(appContext);
        if (bin == null)
            throw new IOException("aria2 binary is not available for this device");

        File dataDir = Aria2Binary.getDataDir(appContext);
        File tmpRoot = Aria2Binary.getTempRoot(appContext);
        if ((!dataDir.exists() && !dataDir.mkdirs()) ||
                (!tmpRoot.exists() && !tmpRoot.mkdirs()))
            throw new IOException("Unable to create aria2 working directory");

        killStaleDaemons();

        File caFile = Aria2Binary.getCaFile(appContext);
        File logFile = new File(dataDir, "aria2.log");
        if (logFile.length() > 1024 * 1024) {
            //noinspection ResultOfMethodCallIgnored
            logFile.delete();
        }

        SettingsRepository pref = RepositoryHelper.getSettingsRepository(appContext);

        port = findFreePort();
        secret = randomHex(16);

        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());
        cmd.add("--no-conf=true");
        cmd.add("--enable-rpc=true");
        cmd.add("--rpc-listen-all=false");
        cmd.add("--rpc-listen-port=" + port);
        cmd.add("--rpc-secret=" + secret);
        cmd.add("--rpc-allow-origin-all=true");
        cmd.add("--dir=" + tmpRoot.getAbsolutePath());
        cmd.add("--continue=" + pref.aria2Continue());
        cmd.add("--file-allocation=" + sanitizeFileAllocation(pref.aria2FileAllocation()));
        cmd.add("--split=" + clamp(pref.aria2Split(), 1, 16));
        cmd.add("--max-connection-per-server=" +
                clamp(pref.aria2MaxConnectionPerServer(), 1, 16));
        cmd.add("--min-split-size=" + sanitizeMinSplitSize(pref.aria2MinSplitSize()));
        cmd.add("--max-concurrent-downloads=" + Math.max(1, pref.maxActiveDownloads()));
        cmd.add("--max-tries=" + Math.max(1, pref.maxDownloadRetries()));
        cmd.add("--retry-wait=5");
        int timeoutSec = timeoutSeconds(pref.timeout());
        cmd.add("--timeout=" + timeoutSec);
        cmd.add("--connect-timeout=" + timeoutSec);
        cmd.add("--check-certificate=true");
        cmd.add("--ca-certificate=" + caFile.getAbsolutePath());
        cmd.add("--optimize-concurrent-downloads=true");
        cmd.add("--auto-file-renaming=false");
        cmd.add("--allow-overwrite=true");
        cmd.add("--remote-time=true");
        cmd.add("--content-disposition-default-utf8=true");
        cmd.add("--seed-time=0");
        cmd.add("--seed-ratio=0");
        cmd.add("--console-log-level=warn");
        cmd.add("--log-level=warn");
        cmd.add("--log=" + logFile.getAbsolutePath());
        cmd.add("--summary-interval=0");
        cmd.add("--auto-save-interval=30");
        cmd.add("--disk-cache=32M");
        cmd.add("--max-overall-upload-limit=0");
        if (pref.speedLimit() > 0)
            cmd.add("--max-overall-download-limit=" + (pref.speedLimit() * 1024L));

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.environment().put("HOME", dataDir.getAbsolutePath());

        process = pb.start();
        running = true;
        lastOutput = null;
        AppLog.i(TAG, "daemon start bin=" + bin.getAbsolutePath() + " port=" + port);
        drainOutput(process, logFile);

        client = new Aria2Client(port, secret);

        long deadline = System.currentTimeMillis() + 12000;
        Exception last = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                client.getVersion();
                Log.i(TAG, "aria2 daemon started on port " + port);
                AppLog.i(TAG, "daemon ready port=" + port);
                return;
            } catch (Exception e) {
                last = e;
                if (!isProcessAlive(process)) {
                    running = false;
                    String tail = lastOutput != null ? lastOutput : readLogTail(logFile);
                    AppLog.e(TAG, "daemon exited during startup: " + tail);
                    throw new IOException("aria2 exited during startup: " + tail, last);
                }
                Thread.sleep(150);
            }
        }

        running = false;
        process.destroy();
        process = null;
        client = null;
        String tail = readLogTail(logFile);
        AppLog.e(TAG, "daemon did not start: " + tail);
        throw new IOException("aria2 did not start: " + tail, last);
    }

    /*
     * An aria2 child can outlive the app if Android kills the process abruptly.
     * Clean it up on the next start so it does not keep the RPC port or the file busy.
     */
    private void killStaleDaemons()
    {
        File[] entries = new File("/proc").listFiles();
        if (entries == null)
            return;
        int myPid = android.os.Process.myPid();
        for (File entry : entries) {
            String name = entry.getName();
            if (!name.matches("\\d+"))
                continue;
            int pid;
            try {
                pid = Integer.parseInt(name);
            } catch (NumberFormatException e) {
                continue;
            }
            if (pid == myPid)
                continue;
            String cmdline = readSmallFile(new File(entry, "cmdline"));
            if (cmdline != null && cmdline.contains("libaria2c")) {
                try {
                    android.os.Process.killProcess(pid);
                    AppLog.i(TAG, "killed stale aria2 pid=" + pid);
                } catch (Exception e) {
                    /* Different UID or already gone */
                }
            }
        }
    }

    @Nullable
    private static String readSmallFile(@NonNull File file)
    {
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[512];
            int n = in.read(buf);
            if (n <= 0)
                return null;
            return new String(buf, 0, n).replace('\0', ' ').trim();
        } catch (IOException e) {
            return null;
        }
    }

    private static int clamp(int value, int min, int max)
    {
        return Math.max(min, Math.min(max, value));
    }

    /*
     * Download Navi stores the timeout in milliseconds, aria2 expects seconds (1-600).
     */
    private static int timeoutSeconds(int timeoutMs)
    {
        if (timeoutMs <= 0)
            return 60;
        return clamp((int)Math.ceil(timeoutMs / 1000.0), 1, 600);
    }

    private static String sanitizeFileAllocation(String value)
    {
        if ("none".equals(value) || "prealloc".equals(value) ||
                "trunc".equals(value) || "falloc".equals(value))
            return value;
        return "prealloc";
    }

    /*
     * aria2 accepts 1M-1024M here. A bad value makes the whole daemon exit.
     */
    private static String sanitizeMinSplitSize(String value)
    {
        if (value == null)
            return "1M";
        Matcher m = Pattern.compile("^(\\d+)([KMG])$")
                .matcher(value.trim().toUpperCase(Locale.US));
        if (!m.matches())
            return "1M";
        long n = Long.parseLong(m.group(1));
        String unit = m.group(2);
        long bytes = n * (unit.equals("K") ? 1024L :
                unit.equals("M") ? 1024L * 1024L : 1024L * 1024L * 1024L);
        if (bytes < 1024L * 1024L)
            return "1M";
        if (bytes > 1024L * 1024L * 1024L)
            return "1024M";
        return n + unit;
    }

    private void drainOutput(Process p, File logFile)
    {
        Thread t = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    lastOutput = line;
                    Log.d(TAG, line);
                    AppLog.d(TAG, "aria2: " + line);
                }
            } catch (IOException e) {
                /* Process closed */
            }
        }, "aria2-output");
        t.setDaemon(true);
        t.start();

        Thread watchdog = new Thread(() -> {
            try {
                p.waitFor();
            } catch (InterruptedException e) {
                /* Ignore */
            }
            running = false;
        }, "aria2-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    private boolean isProcessAlive(Process p)
    {
        try {
            p.exitValue();
            return false;
        } catch (IllegalThreadStateException e) {
            return true;
        }
    }

    private String readLogTail(File logFile)
    {
        if (!logFile.exists())
            return "(no log)";
        try (BufferedReader br = new BufferedReader(new java.io.FileReader(logFile))) {
            String line;
            String last = null;
            while ((line = br.readLine()) != null)
                last = line;
            return last == null ? "(empty log)" : last;
        } catch (IOException e) {
            return "(unable to read log)";
        }
    }

    private static int findFreePort() throws IOException
    {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        }
    }

    private static String randomHex(int bytes)
    {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte v : b)
            sb.append(String.format("%02x", v));
        return sb.toString();
    }
}
