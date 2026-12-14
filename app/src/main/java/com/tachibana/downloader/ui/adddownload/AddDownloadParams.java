/*
 * Copyright (C) 2018-2022 Tachibana General Laboratories, LLC
 * Copyright (C) 2018-2022 Yaroslav Pronin <proninyaroslav@mail.ru>
 * Copyright (C) 2020 8176135 <elsecaller@8176135.xyz>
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

package com.tachibana.downloader.ui.adddownload;

import android.net.Uri;

import androidx.databinding.BaseObservable;
import androidx.databinding.Bindable;
import androidx.databinding.library.baseAdapters.BR;

import com.tachibana.downloader.core.model.data.entity.DownloadInfo;

public class AddDownloadParams extends BaseObservable
{
    private String url;
    /* SAF or filesystem storage */
    private Uri dirPath;
    /* Equal with dirPath in case if the path is non-SAF path */
    private String dirName;
    private long storageFreeSpace = -1;
    private String fileName;
    private String description;
    private String mimeType = "application/octet-stream";
    private String etag;
    private String referer;
    private String userAgent;
    private int numPieces = DownloadInfo.MIN_PIECES;
    private long totalBytes = -1;
    private boolean unmeteredConnectionsOnly;
    private boolean partialSupport = true;
    private boolean retry;
    private boolean replaceFile;
    private String checksum;
    private boolean uncompressArchive;
    /* Engine used for this download (DownloadInfo.ENGINE_*) */
    private int engine = DownloadInfo.ENGINE_NATIVE;
    private String cookie;
    private int aria2Split = 16;
    private int aria2MaxConnectionPerServer = 16;
    private String aria2MinSplitSize = "1M";
    private String aria2FileAllocation = "prealloc";
    private boolean aria2Continue = true;
    private boolean aria2CheckIntegrity = true;
    private String aria2CustomOptions = "";

    @Bindable
    public String getUrl()
    {
        return url;
    }

    public void setUrl(String url)
    {
        this.url = url;
        notifyPropertyChanged(BR.url);
    }

    @Bindable
    public Uri getDirPath()
    {
        return dirPath;
    }

    public void setDirPath(Uri dirPath)
    {
        this.dirPath = dirPath;
        notifyPropertyChanged(BR.dirPath);
    }

    @Bindable
    public String getDirName()
    {
        return dirName;
    }

    public void setDirName(String dirName)
    {
        this.dirName = dirName;
        notifyPropertyChanged(BR.dirName);
    }

    @Bindable
    public long getStorageFreeSpace()
    {
        return storageFreeSpace;
    }

    public void setStorageFreeSpace(long storageFreeSpace)
    {
        this.storageFreeSpace = storageFreeSpace;
        notifyPropertyChanged(BR.storageFreeSpace);
    }

    @Bindable
    public String getFileName()
    {
        return fileName;
    }

    public void setFileName(String fileName)
    {
        this.fileName = fileName;
        notifyPropertyChanged(BR.fileName);
    }

    @Bindable
    public String getDescription()
    {
        return description;
    }

    public void setDescription(String description)
    {
        this.description = description;
        notifyPropertyChanged(BR.description);
    }

    public String getMimeType()
    {
        return mimeType;
    }

    public void setMimeType(String mimeType)
    {
        this.mimeType = mimeType;
    }

    public String getEtag()
    {
        return etag;
    }

    public void setEtag(String etag)
    {
        this.etag = etag;
    }

    @Bindable
    public String getReferer()
    {
        return referer;
    }

    public void setReferer(String referer)
    {
        this.referer = referer;
        notifyPropertyChanged(BR.referer);
    }

    public String getUserAgent()
    {
        return userAgent;
    }

    public void setUserAgent(String userAgent)
    {
        this.userAgent = userAgent;
    }

    @Bindable
    public int getNumPieces()
    {
        return numPieces;
    }

    public void setNumPieces(int numPieces)
    {
        this.numPieces = numPieces;
        notifyPropertyChanged(BR.numPieces);
    }

    @Bindable
    public long getTotalBytes()
    {
        return totalBytes;
    }

    public void setTotalBytes(long totalBytes)
    {
        this.totalBytes = totalBytes;
        notifyPropertyChanged(BR.totalBytes);
    }

    @Bindable
    public boolean isUnmeteredConnectionsOnly()
    {
        return unmeteredConnectionsOnly;
    }

    public void setUnmeteredConnectionsOnly(boolean unmeteredConnectionsOnly)
    {
        this.unmeteredConnectionsOnly = unmeteredConnectionsOnly;
        notifyPropertyChanged(BR.unmeteredConnectionsOnly);
    }

    public boolean isPartialSupport()
    {
        return partialSupport;
    }

    public void setPartialSupport(boolean partialSupport)
    {
        this.partialSupport = partialSupport;
    }

    @Bindable
    public boolean isRetry()
    {
        return retry;
    }

    public void setRetry(boolean retry)
    {
        this.retry = retry;
        notifyPropertyChanged(BR.retry);
    }

    @Bindable
    public boolean isReplaceFile()
    {
        return replaceFile;
    }

    public void setReplaceFile(boolean replaceFile)
    {
        this.replaceFile = replaceFile;
        notifyPropertyChanged(BR.replaceFile);
    }

    @Bindable
    public String getChecksum()
    {
        return checksum;
    }

    public void setChecksum(String checksum)
    {
        this.checksum = checksum;
        notifyPropertyChanged(BR.checksum);
    }

    @Bindable
    public boolean isUncompressArchive() {
        return uncompressArchive;
    }

    public void setUncompressArchive(boolean uncompressArchive) {
        this.uncompressArchive = uncompressArchive;
        notifyPropertyChanged(BR.uncompressArchive);
    }

    @Bindable
    public int getEngine()
    {
        return engine;
    }

    public void setEngine(int engine)
    {
        this.engine = engine;
        notifyPropertyChanged(BR.engine);
    }

    public String getCookie()
    {
        return cookie;
    }

    public void setCookie(String cookie)
    {
        this.cookie = cookie;
    }

    @Bindable
    public int getAria2Split()
    {
        return aria2Split;
    }

    public void setAria2Split(int aria2Split)
    {
        this.aria2Split = aria2Split;
        notifyPropertyChanged(BR.aria2Split);
    }

    @Bindable
    public int getAria2MaxConnectionPerServer()
    {
        return aria2MaxConnectionPerServer;
    }

    public void setAria2MaxConnectionPerServer(int aria2MaxConnectionPerServer)
    {
        this.aria2MaxConnectionPerServer = aria2MaxConnectionPerServer;
        notifyPropertyChanged(BR.aria2MaxConnectionPerServer);
    }

    @Bindable
    public String getAria2MinSplitSize()
    {
        return aria2MinSplitSize;
    }

    public void setAria2MinSplitSize(String aria2MinSplitSize)
    {
        this.aria2MinSplitSize = aria2MinSplitSize;
        notifyPropertyChanged(BR.aria2MinSplitSize);
    }

    @Bindable
    public String getAria2FileAllocation()
    {
        return aria2FileAllocation;
    }

    public void setAria2FileAllocation(String aria2FileAllocation)
    {
        this.aria2FileAllocation = aria2FileAllocation;
        notifyPropertyChanged(BR.aria2FileAllocation);
    }

    @Bindable
    public boolean isAria2Continue()
    {
        return aria2Continue;
    }

    public void setAria2Continue(boolean aria2Continue)
    {
        this.aria2Continue = aria2Continue;
        notifyPropertyChanged(BR.aria2Continue);
    }

    @Bindable
    public boolean isAria2CheckIntegrity()
    {
        return aria2CheckIntegrity;
    }

    public void setAria2CheckIntegrity(boolean aria2CheckIntegrity)
    {
        this.aria2CheckIntegrity = aria2CheckIntegrity;
        notifyPropertyChanged(BR.aria2CheckIntegrity);
    }

    @Bindable
    public String getAria2CustomOptions()
    {
        return aria2CustomOptions;
    }

    public void setAria2CustomOptions(String aria2CustomOptions)
    {
        this.aria2CustomOptions = aria2CustomOptions;
        notifyPropertyChanged(BR.aria2CustomOptions);
    }

    public String buildAria2Options()
    {
        StringBuilder sb = new StringBuilder();
        sb.append("split=").append(Math.max(1, aria2Split)).append('\n');
        sb.append("max-connection-per-server=")
                .append(Math.max(1, aria2MaxConnectionPerServer)).append('\n');
        if (aria2MinSplitSize != null && !aria2MinSplitSize.isEmpty())
            sb.append("min-split-size=").append(aria2MinSplitSize).append('\n');
        if (aria2FileAllocation != null && !aria2FileAllocation.isEmpty())
            sb.append("file-allocation=").append(aria2FileAllocation).append('\n');
        sb.append("continue=").append(aria2Continue).append('\n');
        sb.append("check-integrity=").append(aria2CheckIntegrity);
        if (aria2CustomOptions != null && !aria2CustomOptions.trim().isEmpty())
            sb.append('\n').append(aria2CustomOptions.trim());
        return sb.toString();
    }

    @Override
    public String toString() {
        return "AddDownloadParams{" +
                "url='" + url + '\'' +
                ", dirPath=" + dirPath +
                ", dirName='" + dirName + '\'' +
                ", storageFreeSpace=" + storageFreeSpace +
                ", fileName='" + fileName + '\'' +
                ", description='" + description + '\'' +
                ", mimeType='" + mimeType + '\'' +
                ", etag='" + etag + '\'' +
                ", referer='" + referer + '\'' +
                ", userAgent='" + userAgent + '\'' +
                ", numPieces=" + numPieces +
                ", totalBytes=" + totalBytes +
                ", unmeteredConnectionsOnly=" + unmeteredConnectionsOnly +
                ", partialSupport=" + partialSupport +
                ", retry=" + retry +
                ", replaceFile=" + replaceFile +
                ", checksum='" + checksum + '\'' +
                ", uncompressArchive=" + uncompressArchive +
                ", engine=" + engine +
                ", aria2Split=" + aria2Split +
                ", aria2MaxConnectionPerServer=" + aria2MaxConnectionPerServer +
                ", aria2MinSplitSize='" + aria2MinSplitSize + '\'' +
                ", aria2FileAllocation='" + aria2FileAllocation + '\'' +
                ", aria2Continue=" + aria2Continue +
                ", aria2CheckIntegrity=" + aria2CheckIntegrity +
                ", aria2CustomOptions='" + aria2CustomOptions + '\'' +
                '}';
    }
}
