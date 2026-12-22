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

public final class TelegramChatEntry
{
    @NonNull public final TdApi.Chat chat;
    public final boolean archived;
    public final boolean bot;

    public TelegramChatEntry(@NonNull TdApi.Chat chat, boolean archived, boolean bot)
    {
        this.chat = chat;
        this.archived = archived;
        this.bot = bot;
    }

    public boolean isPrivate()
    {
        return chat.type instanceof TdApi.ChatTypePrivate
                || chat.type instanceof TdApi.ChatTypeSecret;
    }

    public boolean isChannel()
    {
        return chat.type instanceof TdApi.ChatTypeSupergroup
                && ((TdApi.ChatTypeSupergroup)chat.type).isChannel;
    }

    public boolean isGroup()
    {
        return chat.type instanceof TdApi.ChatTypeBasicGroup
                || (chat.type instanceof TdApi.ChatTypeSupergroup
                && !((TdApi.ChatTypeSupergroup)chat.type).isChannel);
    }
}
