package com.tachibana.downloader.core.system;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.List;

/*
 * Converts a storage Uri into a real filesystem directory when possible.
 * Aria2 can only write to real paths, not to SAF document Uris.
 */
public final class StorageUtils
{
    private StorageUtils() {}

    @Nullable
    public static File resolveRealDir(@NonNull Context context, @Nullable Uri uri)
    {
        if (uri == null)
            return null;

        String scheme = uri.getScheme();
        if ("file".equals(scheme))
            return writableDir(new File(uri.getPath()));

        if (!"content".equals(scheme))
            return null;

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N)
            return null;

        try {
            if (!DocumentsContract.isTreeUri(uri))
                return null;

            String authority = uri.getAuthority();
            String docId = DocumentsContract.getTreeDocumentId(uri);
            if (docId == null)
                return null;

            if ("com.android.externalstorage.documents".equals(authority)) {
                String[] parts = docId.split(":", 2);
                String volume = parts[0];
                String relative = parts.length > 1 ? parts[1] : "";
                File base = volumeRoot(context, volume);
                if (base == null)
                    return null;
                return writableDir(new File(base, relative));
            }
        } catch (Exception ignored) {
            /* Unsupported provider */
        }

        return null;
    }
    @Nullable
    private static File volumeRoot(@NonNull Context context, @NonNull String volume)
    {
        if ("primary".equalsIgnoreCase(volume))
            return Environment.getExternalStorageDirectory();

        if (volume.startsWith("raw:"))
            return new File(volume.substring(4));

        StorageManager sm = (StorageManager)context.getSystemService(Context.STORAGE_SERVICE);
        if (sm != null) {
            List<StorageVolume> volumes = sm.getStorageVolumes();
            for (StorageVolume v : volumes) {
                String uuid = v.getUuid();
                if (uuid != null && uuid.equalsIgnoreCase(volume)) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                        return v.getDirectory();
                    return new File("/storage/" + volume);
                }
            }
        }

        return new File("/storage/" + volume);
    }

    @Nullable
    private static File writableDir(@Nullable File dir)
    {
        if (dir == null || !dir.isDirectory() || !dir.canWrite())
            return null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                isPublicDir(dir) && !Environment.isExternalStorageManager())
            return null;
        return dir;
    }

    private static boolean isPublicDir(@NonNull File dir)
    {
        try {
            String path = dir.getCanonicalPath();
            String root = Environment.getExternalStorageDirectory().getCanonicalPath();
            if (!path.startsWith(root))
                return false;
            String relative = path.substring(root.length());
            return !relative.startsWith("/Android/data") &&
                    !relative.startsWith("/Android/obb");
        } catch (Exception e) {
            return false;
        }
    }
}
