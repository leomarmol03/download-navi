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

package com.tachibana.downloader.core.telegram;

import androidx.annotation.NonNull;

import org.drinkless.tdlib.TdApi;

public final class TelegramSearchResult
{
    @NonNull public final TdApi.Message message;
    @NonNull public final String chatTitle;

    public TelegramSearchResult(@NonNull TdApi.Message message, @NonNull String chatTitle)
    {
        this.message = message;
        this.chatTitle = chatTitle;
    }
}
