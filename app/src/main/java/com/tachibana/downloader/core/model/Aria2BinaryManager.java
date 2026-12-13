package com.tachibana.downloader.core.model;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Resolves the bundled executable and supports verified ABI-specific upstream updates. */
public final class Aria2BinaryManager {
    private static final String RELEASES_API = "https://api.github.com/repos/R0N1n-dev/aria2-android-fork/releases/latest";
    private static final String ARCHIVE_NAME = "aria2-android-binaries.zip";
    private static final long MAX_ARCHIVE_BYTES = 120L * 1024L * 1024L;
    private static final long MAX_BINARY_BYTES = 48L * 1024L * 1024L;
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    private Aria2BinaryManager() { }

    @NonNull
    public static File getExecutable(@NonNull Context context) {
        File updated = new File(new File(context.getApplicationContext().getFilesDir(), "aria2"), "aria2c");
        if (updated.isFile() && updated.canExecute()) return updated;
        return new File(context.getApplicationInfo().nativeLibraryDir, "libaria2.so");
    }

    public interface UpdateCallback {
        void onFinished(String version, Throwable error);
    }

    /** Downloads the upstream ARMv7 release, verifies GitHub's SHA-256 digest and ELF ABI,
     * then atomically replaces the app-private executable. The bundled copy remains untouched. */
    public static void update(@NonNull Context context, @NonNull UpdateCallback callback) {
        Context app = context.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        EXECUTOR.execute(() -> {
            String version = null;
            Throwable failure = null;
            try {
                JSONObject release = getJson(RELEASES_API);
                version = release.optString("tag_name", "");
                JSONArray assets = release.optJSONArray("assets");
                JSONObject archive = null;
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject asset = assets.optJSONObject(i);
                        if (asset != null && ARCHIVE_NAME.equals(asset.optString("name"))) {
                            archive = asset;
                            break;
                        }
                    }
                }
                if (archive == null) throw new IllegalStateException("No ARMv7 aria2 release asset was found");
                long advertisedSize = archive.optLong("size", -1);
                if (advertisedSize <= 0 || advertisedSize > MAX_ARCHIVE_BYTES)
                    throw new IllegalStateException("aria2 release archive size is invalid");
                String digest = archive.optString("digest", "");
                if (!digest.startsWith("sha256:"))
                    throw new IllegalStateException("Upstream release has no SHA-256 digest");

                File tempZip = new File(app.getCacheDir(), "aria2-update.zip.part");
                download(archive.getString("browser_download_url"), tempZip, advertisedSize);
                if (!digest.substring("sha256:".length()).equalsIgnoreCase(sha256(tempZip)))
                    throw new SecurityException("aria2 update checksum verification failed");

                File updateDir = new File(app.getFilesDir(), "aria2");
                if (!updateDir.exists() && !updateDir.mkdirs())
                    throw new IllegalStateException("Cannot prepare aria2 update directory");
                File candidate = new File(updateDir, "aria2c.new");
                extractArmv7(tempZip, candidate);
                tempZip.delete();
                if (!isArmv7Elf(candidate) || !candidate.setExecutable(true, true))
                    throw new SecurityException("The downloaded aria2 binary is not a runnable ARMv7 executable");
                verifyExecutable(candidate);

                File current = new File(updateDir, "aria2c");
                File backup = new File(updateDir, "aria2c.old");
                backup.delete();
                if (current.exists() && !current.renameTo(backup))
                    throw new IllegalStateException("Could not preserve the current aria2 executable");
                if (!candidate.renameTo(current)) {
                    if (backup.exists()) backup.renameTo(current);
                    throw new IllegalStateException("Could not install the aria2 update");
                }
                backup.delete();
                app.getSharedPreferences("aria2", Context.MODE_PRIVATE).edit()
                        .putString("updated_version", version).apply();
            } catch (Throwable t) {
                failure = t;
            }
            final String completedVersion = version;
            final Throwable completedFailure = failure;
            main.post(() -> callback.onFinished(completedVersion, completedFailure));
        });
    }

    private static JSONObject getJson(String address) throws Exception {
        HttpURLConnection connection = (HttpURLConnection)new URL(address).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(20000);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        connection.setRequestProperty("User-Agent", "Download-Navi-Aria2-Updater");
        try (InputStream in = new BufferedInputStream(connection.getInputStream())) {
            byte[] data = readBounded(in, 1024 * 1024);
            return new JSONObject(new String(data, java.nio.charset.StandardCharsets.UTF_8));
        } finally {
            connection.disconnect();
        }
    }

    private static void download(String address, File target, long expectedSize) throws Exception {
        HttpURLConnection connection = (HttpURLConnection)new URL(address).openConnection();
        connection.setInstanceFollowRedirects(true);
        connection.setConnectTimeout(20000);
        connection.setReadTimeout(60000);
        connection.setRequestProperty("User-Agent", "Download-Navi-Aria2-Updater");
        try (InputStream in = new BufferedInputStream(connection.getInputStream());
             FileOutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int count;
            while ((count = in.read(buffer)) != -1) {
                total += count;
                if (total > MAX_ARCHIVE_BYTES) throw new IllegalStateException("aria2 update is too large");
                out.write(buffer, 0, count);
            }
            out.getFD().sync();
            if (total != expectedSize) throw new IllegalStateException("aria2 update archive length mismatch");
        } finally {
            connection.disconnect();
        }
    }

    private static void extractArmv7(File archive, File target) throws Exception {
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName().replace('\\', '/');
                if (!entry.isDirectory() && name.endsWith("bin/armeabi-v7a/bin/aria2c")) {
                    try (BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
                        byte[] buffer = new byte[64 * 1024];
                        long total = 0;
                        int count;
                        while ((count = zip.read(buffer)) != -1) {
                            total += count;
                            if (total > MAX_BINARY_BYTES) throw new IllegalStateException("aria2 binary is too large");
                            out.write(buffer, 0, count);
                        }
                    }
                    if (target.length() == 0) throw new IllegalStateException("aria2 binary is empty");
                    return;
                }
                zip.closeEntry();
            }
        }
        throw new IllegalStateException("The release archive did not contain the ARMv7 aria2 binary");
    }

    private static boolean isArmv7Elf(File file) throws Exception {
        try (InputStream in = new FileInputStream(file)) {
            byte[] header = new byte[20];
            int offset = 0;
            while (offset < header.length) {
                int count = in.read(header, offset, header.length - offset);
                if (count < 0) return false;
                offset += count;
            }
            // ELF32, little-endian, e_machine = EM_ARM (40).
            return header[0] == 0x7f && header[1] == 'E' && header[2] == 'L' && header[3] == 'F'
                    && header[4] == 1 && header[5] == 1
                    && (header[18] & 0xff) == 40 && (header[19] & 0xff) == 0;
        }
    }

    private static void verifyExecutable(File executable) throws Exception {
        Process process = new ProcessBuilder(executable.getAbsolutePath(), "--version")
                .redirectErrorStream(true).start();
        byte[] output = readBounded(process.getInputStream(), 16 * 1024);
        int code = process.waitFor();
        if (code != 0 || output.length == 0)
            throw new SecurityException("The aria2 update failed its executable self-test");
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = in.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        byte[] hash = digest.digest();
        StringBuilder text = new StringBuilder(hash.length * 2);
        for (byte b : hash) text.append(String.format(Locale.US, "%02x", b & 0xff));
        return text.toString();
    }

    private static byte[] readBounded(InputStream in, int limit) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) != -1) {
            if (out.size() + count > limit) throw new IllegalStateException("Response exceeds size limit");
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }
}
