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
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tachibana.downloader.core.log.AppLog;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/*
 * Manages the aria2c executable.
 *
 * The bundled binary ships as jniLibs/<abi>/libaria2c.so so Android extracts it
 * as an executable native library. A user-supplied update is stored in filesDir and is
 * used only if the platform allows executing it (Android 10+ blocks exec of app data).
 */
public final class Aria2Binary
{
    private static final String TAG = Aria2Binary.class.getSimpleName();
    private static final String BUNDLED_NAME = "libaria2c.so";
    private static final String UPDATE_NAME = "aria2c";
    private static final String CA_ASSET = "cacert.pem";
    private static final String CA_FILE = "cacert.pem";

    private static volatile Boolean available;

    private Aria2Binary() {}

    public static File getDataDir(@NonNull Context context)
    {
        return new File(context.getFilesDir(), "aria2");
    }

    public static File getBinDir(@NonNull Context context)
    {
        return new File(getDataDir(context), "bin");
    }

    public static File getTempRoot(@NonNull Context context)
    {
        return new File(getDataDir(context), "tmp");
    }

    public static boolean isSupportedAbi()
    {
        String[] abis = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP ?
                Build.SUPPORTED_ABIS : new String[] { Build.CPU_ABI };
        for (String abi : abis) {
            if ("arm64-v8a".equals(abi) || "aarch64".equals(abi) ||
                    "armeabi-v7a".equals(abi) || "armv7l".equals(abi) ||
                    "armeabi".equals(abi))
                return true;
        }
        return false;
    }

    @Nullable
    public static File getBundledBinary(@NonNull Context context)
    {
        File f = new File(context.getApplicationInfo().nativeLibraryDir, BUNDLED_NAME);
        return f.exists() ? f : null;
    }

    @Nullable
    public static File getUpdatedBinary(@NonNull Context context)
    {
        File f = new File(getBinDir(context), UPDATE_NAME);
        return f.exists() ? f : null;
    }

    @Nullable
    public static synchronized File ensureBinary(@NonNull Context context)
    {
        if (!isSupportedAbi()) {
            available = false;
            AppLog.w(TAG, "unsupported ABI");
            return null;
        }

        File updated = getUpdatedBinary(context);
        if (updated != null && updated.canExecute() && testBinary(updated)) {
            available = true;
            AppLog.i(TAG, "using updated binary " + updated);
            return updated;
        }

        File bundled = getBundledBinary(context);
        if (bundled != null) {
            //noinspection ResultOfMethodCallIgnored
            bundled.setExecutable(true, false);
            if (testBinary(bundled)) {
                available = true;
                AppLog.i(TAG, "using bundled binary " + bundled);
                return bundled;
            }
        }

        available = false;
        AppLog.e(TAG, "no usable aria2 binary");
        return null;
    }

    public static boolean isAvailable(@NonNull Context context)
    {
        if (available == null)
            ensureBinary(context);
        return Boolean.TRUE.equals(available);
    }

    /*
     * Cheap check that never spawns a process. Safe to call from the UI thread.
     */
    public static boolean isAvailableQuick(@NonNull Context context)
    {
        if (!isSupportedAbi())
            return false;
        File updated = getUpdatedBinary(context);
        if (updated != null && updated.canExecute())
            return true;
        return getBundledBinary(context) != null;
    }

    public static void invalidate()
    {
        available = null;
        AppLog.i(TAG, "binary cache invalidated");
    }

    public static boolean isUsingUpdatedBinary(@NonNull Context context)
    {
        File updated = getUpdatedBinary(context);
        return updated != null && updated.canExecute();
    }

    @Nullable
    public static String version(@NonNull Context context)
    {
        File bin = ensureBinary(context);
        if (bin == null)
            return null;
        String out = runForOutput(bin, 4000);
        if (out == null)
            return null;
        for (String line : out.split("\n")) {
            line = line.trim();
            if (line.toLowerCase().startsWith("aria2 version"))
                return line;
        }
        return null;
    }

    public static boolean testBinary(@NonNull File bin)
    {
        String out = runForOutput(bin, 4000);
        return out != null && out.toLowerCase().contains("aria2 version");
    }

    /*
     * Installs a user supplied aria2 binary. Returns true only if the new binary can
     * actually be executed on this device.
     */
    public static synchronized boolean installUpdate(@NonNull Context context, @NonNull InputStream in)
            throws IOException
    {
        File dir = getBinDir(context);
        if (!dir.exists() && !dir.mkdirs())
            throw new IOException("Unable to create " + dir);

        File tmp = new File(dir, UPDATE_NAME + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            copy(in, out);
        }
        //noinspection ResultOfMethodCallIgnored
        tmp.setExecutable(true, false);

        if (!testBinary(tmp)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }

        File dest = new File(dir, UPDATE_NAME);
        //noinspection ResultOfMethodCallIgnored
        dest.delete();
        if (!tmp.renameTo(dest)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("Unable to install aria2 binary");
        }
        //noinspection ResultOfMethodCallIgnored
        dest.setExecutable(true, false);
        invalidate();
        return true;
    }

    public static void removeUpdate(@NonNull Context context)
    {
        File f = new File(getBinDir(context), UPDATE_NAME);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
        invalidate();
    }

    /*
     * Extracts the bundled CA bundle used by aria2 for HTTPS verification.
     */
    @NonNull
    public static File getCaFile(@NonNull Context context) throws IOException
    {
        File dir = getDataDir(context);
        if (!dir.exists() && !dir.mkdirs())
            throw new IOException("Unable to create " + dir);

        File ca = new File(dir, CA_FILE);
        if (ca.exists() && ca.length() > 0)
            return ca;

        try (InputStream in = context.getAssets().open(CA_ASSET);
             OutputStream out = new FileOutputStream(ca)) {
            copy(in, out);
        }
        return ca;
    }

    @Nullable
    private static String runForOutput(@NonNull File bin, long timeoutMs)
    {
        Process process = null;
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(), "--version");
            pb.redirectErrorStream(true);
            process = pb.start();
            final Process p = process;
            Future<String> reader = exec.submit(() -> {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while ((line = br.readLine()) != null)
                        sb.append(line).append('\n');
                }
                return sb.toString();
            });

            String out = reader.get(timeoutMs, TimeUnit.MILLISECONDS);
            return out;

        } catch (Exception e) {
            Log.w(TAG, "Unable to run " + bin + ": " + e.getMessage());
            if (process != null)
                process.destroy();
            return null;

        } finally {
            exec.shutdownNow();
        }
    }

    private static void copy(@NonNull InputStream in, @NonNull OutputStream out) throws IOException
    {
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0)
            out.write(buf, 0, n);
    }
}
