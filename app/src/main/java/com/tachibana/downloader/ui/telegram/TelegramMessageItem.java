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

package com.tachibana.downloader.ui.telegram;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tachibana.downloader.core.telegram.TelegramFileExtractor;

import org.drinkless.tdlib.TdApi;

final class TelegramMessageItem
{
    @NonNull final TdApi.Message message;
    @NonNull final TelegramFileExtractor.Extracted extracted;
    @Nullable final String chatTitle;

    TelegramMessageItem(@NonNull TdApi.Message message)
    {
        this(message, null);
    }

    TelegramMessageItem(@NonNull TdApi.Message message, @Nullable String chatTitle)
    {
        this.message = message;
        this.extracted = TelegramFileExtractor.extract(message);
        this.chatTitle = chatTitle;
    }
}
