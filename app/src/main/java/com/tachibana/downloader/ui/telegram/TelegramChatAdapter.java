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

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.tachibana.downloader.R;
import com.tachibana.downloader.core.telegram.TelegramChatEntry;

import org.drinkless.tdlib.TdApi;

import java.util.ArrayList;
import java.util.List;

class TelegramChatAdapter extends RecyclerView.Adapter<TelegramChatAdapter.ViewHolder>
{
    interface OnChatClickListener
    {
        void onChatClick(@NonNull TelegramChatEntry entry);
    }

    private final List<TelegramChatEntry> chats = new ArrayList<>();
    private final OnChatClickListener listener;

    TelegramChatAdapter(@NonNull OnChatClickListener listener)
    {
        this.listener = listener;
    }

    void setChats(@NonNull List<TelegramChatEntry> values)
    {
        chats.clear();
        chats.addAll(values);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType)
    {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_telegram_chat, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position)
    {
        TelegramChatEntry entry = chats.get(position);
        TdApi.Chat chat = entry.chat;
        holder.title.setText(chat.title);
        holder.subtitle.setText(subtitle(holder.itemView, entry));
        holder.itemView.setOnClickListener(v -> listener.onChatClick(entry));
    }

    @Override
    public int getItemCount()
    {
        return chats.size();
    }

    @NonNull
    private static String subtitle(@NonNull View view, @NonNull TelegramChatEntry entry)
    {
        TdApi.Chat chat = entry.chat;
        String type;
        if (entry.bot)
            type = view.getContext().getString(R.string.telegram_chat_bot);
        else if (chat.type instanceof TdApi.ChatTypePrivate)
            type = view.getContext().getString(R.string.telegram_chat_private);
        else if (chat.type instanceof TdApi.ChatTypeBasicGroup)
            type = view.getContext().getString(R.string.telegram_chat_group);
        else if (chat.type instanceof TdApi.ChatTypeSupergroup)
            type = view.getContext().getString(
                    ((TdApi.ChatTypeSupergroup)chat.type).isChannel ?
                            R.string.telegram_chat_channel : R.string.telegram_chat_group);
        else if (chat.type instanceof TdApi.ChatTypeSecret)
            type = view.getContext().getString(R.string.telegram_chat_secret);
        else
            type = view.getContext().getString(R.string.telegram_chat);
        if (entry.archived)
            type += " · " + view.getContext().getString(R.string.telegram_chat_archived);
        if (chat.unreadCount > 0)
            type += " · " + chat.unreadCount + " " +
                    view.getContext().getString(R.string.telegram_unread);
        return type;
    }

    static class ViewHolder extends RecyclerView.ViewHolder
    {
        final TextView title;
        final TextView subtitle;

        ViewHolder(@NonNull View itemView)
        {
            super(itemView);
            title = itemView.findViewById(R.id.chat_title);
            subtitle = itemView.findViewById(R.id.chat_subtitle);
        }
    }
}
