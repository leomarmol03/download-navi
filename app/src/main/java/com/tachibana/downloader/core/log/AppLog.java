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

package com.tachibana.downloader.core.log;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/*
 * Small in-app log ring buffer. Android blocks third-party apps from reading
 * logcat on modern versions, so download diagnostics are kept here instead.
 */
public final class AppLog
{
    public static final int MAX_ENTRIES = 1000;
    private static final long MAX_FILE_BYTES = 512 * 1024;

    private static final Object LOCK = new Object();
    private static final ArrayDeque<String> ENTRIES = new ArrayDeque<>();
    private static final SimpleDateFormat TIME =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private static File logFile;
    private static int version;

    private AppLog() {}

    public static void init(@NonNull Context context)
    {
        synchronized (LOCK) {
            if (logFile != null)
                return;

            File dir = new File(context.getFilesDir(), "logs");
            if (!dir.exists() && !dir.mkdirs())
                return;
            logFile = new File(dir, "download-navi.log");
        }
    }

    public static void d(@NonNull String tag, @NonNull String msg)
    {
        add("D", tag, msg);
    }

    public static void i(@NonNull String tag, @NonNull String msg)
    {
        add("I", tag, msg);
    }

    public static void w(@NonNull String tag, @NonNull String msg)
    {
        add("W", tag, msg);
    }

    public static void e(@NonNull String tag, @NonNull String msg)
    {
        add("E", tag, msg);
    }

    public static void e(@NonNull String tag, @NonNull String msg, @NonNull Throwable t)
    {
        add("E", tag, msg + "\n" + Log.getStackTraceString(t));
    }

    private static void add(String level, String tag, String msg)
    {
        String line = TIME.format(new Date()) + " " + level + "/" + tag + ": " + msg;
        synchronized (LOCK) {
            ENTRIES.addLast(line);
            while (ENTRIES.size() > MAX_ENTRIES)
                ENTRIES.removeFirst();
            version++;
            writeFile(line);
        }
    }

    private static void writeFile(String line)
    {
        if (logFile == null)
            return;

        try {
            if (logFile.length() > MAX_FILE_BYTES) {
                File old = new File(logFile.getParentFile(), "download-navi.1.log");
                //noinspection ResultOfMethodCallIgnored
                old.delete();
                //noinspection ResultOfMethodCallIgnored
                logFile.renameTo(old);
            }
            try (FileWriter writer = new FileWriter(logFile, true)) {
                writer.write(line);
                writer.write('\n');
            }
        } catch (Exception e) {
            /* Logging must never break a download */
        }
    }

    public static int getVersion()
    {
        synchronized (LOCK) {
            return version;
        }
    }

    @NonNull
    public static List<String> snapshot()
    {
        synchronized (LOCK) {
            return new ArrayList<>(ENTRIES);
        }
    }

    @NonNull
    public static String asText()
    {
        StringBuilder sb = new StringBuilder();
        for (String line : snapshot())
            sb.append(line).append('\n');
        return sb.toString();
    }

    public static void clear()
    {
        synchronized (LOCK) {
            ENTRIES.clear();
            version++;
            if (logFile != null && logFile.exists())
                //noinspection ResultOfMethodCallIgnored
                logFile.delete();
        }
    }

    @Nullable
    public static File getFile()
    {
        synchronized (LOCK) {
            return logFile;
        }
    }
}
