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

import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.tachibana.downloader.R;
import com.tachibana.downloader.core.telegram.TelegramSearchResult;
import com.tachibana.downloader.core.telegram.TelegramUtils;

import org.drinkless.tdlib.TdApi;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

class TelegramMessageAdapter extends RecyclerView.Adapter<TelegramMessageAdapter.ViewHolder>
{
    interface Listener
    {
        void onDownload(@NonNull TelegramMessageItem item);
        void onUrl(@NonNull String url);
        void onTelegramLink(@NonNull String url);
    }

    private final List<TelegramMessageItem> items = new ArrayList<>();
    private final Listener listener;

    TelegramMessageAdapter(@NonNull Listener listener)
    {
        this.listener = listener;
    }

    void setMessages(@NonNull List<TdApi.Message> messages)
    {
        items.clear();
        for (TdApi.Message message : messages)
            items.add(new TelegramMessageItem(message));
        notifyDataSetChanged();
    }

    void setSearchResults(@NonNull List<TelegramSearchResult> results)
    {
        items.clear();
        for (TelegramSearchResult result : results)
            items.add(new TelegramMessageItem(result.message, result.chatTitle));
        notifyDataSetChanged();
    }

    void appendMessages(@NonNull List<TdApi.Message> messages)
    {
        int start = items.size();
        for (TdApi.Message message : messages)
            items.add(new TelegramMessageItem(message));
        notifyItemRangeInserted(start, messages.size());
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType)
    {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_telegram_message, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position)
    {
        TelegramMessageItem item = items.get(position);
        TdApi.Message message = item.message;
        holder.title.setText(item.extracted.title);
        holder.meta.setText(meta(holder.itemView, item));
        holder.text.setText(item.extracted.text);
        holder.text.setVisibility(TextUtils.isEmpty(item.extracted.text) ? View.GONE : View.VISIBLE);
        holder.buttons.removeAllViews();

        if (item.extracted.file != null && message.canBeSaved) {
            long size = item.extracted.file.size > 0 ?
                    item.extracted.file.size : item.extracted.file.expectedSize;
            String label = holder.itemView.getContext().getString(R.string.telegram_download);
            if (size > 0)
                label += " (" + Formatter.formatFileSize(holder.itemView.getContext(), size) + ")";
            holder.buttons.addView(makeButton(holder, label,
                    v -> listener.onDownload(item)));
        } else if (item.extracted.file != null) {
            holder.buttons.addView(makeButton(holder,
                    holder.itemView.getContext().getString(R.string.telegram_not_savable),
                    null));
        }

        for (String url : item.extracted.urls) {
            if (TelegramUtils.isTelegramLink(url)) {
                holder.buttons.addView(makeButton(holder,
                        holder.itemView.getContext().getString(R.string.telegram_open_in_telegram),
                        v -> listener.onTelegramLink(url)));
            } else if (TelegramUtils.isHttpLink(url)) {
                holder.buttons.addView(makeButton(holder,
                        holder.itemView.getContext().getString(R.string.telegram_download_aria2),
                        v -> listener.onUrl(url)));
            }
        }
    }

    @NonNull
    private static String meta(@NonNull View view, @NonNull TelegramMessageItem item)
    {
        TdApi.Message message = item.message;
        String date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(new Date(message.date * 1000L));
        if (item.chatTitle != null)
            date = item.chatTitle + " · " + date;
        if (item.extracted.file == null)
            return date;
        long size = item.extracted.file.size > 0 ?
                item.extracted.file.size : item.extracted.file.expectedSize;
        if (size <= 0)
            return date;
        return date + " · " + Formatter.formatFileSize(view.getContext(), size);
    }

    @NonNull
    private static MaterialButton makeButton(@NonNull ViewHolder holder,
                                              @NonNull String text,
                                              @androidx.annotation.Nullable View.OnClickListener click)
    {
        MaterialButton button = new MaterialButton(holder.itemView.getContext());
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(12);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setPadding(18, 4, 18, 4);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = 4;
        button.setLayoutParams(params);
        if (click != null)
            button.setOnClickListener(click);
        else
            button.setEnabled(false);
        return button;
    }

    @Override
    public int getItemCount()
    {
        return items.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder
    {
        final TextView title;
        final TextView meta;
        final TextView text;
        final LinearLayout buttons;

        ViewHolder(@NonNull View itemView)
        {
            super(itemView);
            title = itemView.findViewById(R.id.message_title);
            meta = itemView.findViewById(R.id.message_meta);
            text = itemView.findViewById(R.id.message_text);
            buttons = itemView.findViewById(R.id.button_container);
        }
    }
}
