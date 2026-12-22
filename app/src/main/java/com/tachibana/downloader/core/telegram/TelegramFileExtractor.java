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
import androidx.annotation.Nullable;

import org.drinkless.tdlib.TdApi;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TelegramFileExtractor
{
    private static final Pattern URL_PATTERN =
            Pattern.compile("https?://[^\\s<>\"']+", Pattern.CASE_INSENSITIVE);

    public static final class Extracted
    {
        @Nullable public TdApi.File file;
        @NonNull public String fileName = "telegram_file";
        @NonNull public String mimeType = "application/octet-stream";
        @NonNull public String title = "";
        @NonNull public String text = "";
        @NonNull public List<String> urls = new ArrayList<>();
    }

    private TelegramFileExtractor() {}

    @NonNull
    public static Extracted extract(@NonNull TdApi.Message message)
    {
        Extracted result = new Extracted();
        TdApi.MessageContent content = message.content;
        TdApi.FormattedText formatted = null;

        if (content instanceof TdApi.MessageText) {
            formatted = ((TdApi.MessageText)content).text;
        } else if (content instanceof TdApi.MessageDocument) {
            TdApi.MessageDocument item = (TdApi.MessageDocument)content;
            result.file = item.document.document;
            result.fileName = firstNonEmpty(item.document.fileName, "document_" + message.id);
            result.mimeType = firstNonEmpty(item.document.mimeType, "application/octet-stream");
            result.title = result.fileName;
            formatted = item.caption;
        } else if (content instanceof TdApi.MessageVideo) {
            TdApi.MessageVideo item = (TdApi.MessageVideo)content;
            result.file = item.video.video;
            result.fileName = firstNonEmpty(item.video.fileName, "video_" + message.id + ".mp4");
            result.mimeType = firstNonEmpty(item.video.mimeType, "video/mp4");
            result.title = result.fileName;
            formatted = item.caption;
        } else if (content instanceof TdApi.MessagePhoto) {
            TdApi.MessagePhoto item = (TdApi.MessagePhoto)content;
            TdApi.PhotoSize best = largestPhoto(item.photo);
            if (best != null)
                result.file = best.photo;
            result.fileName = "photo_" + message.id + ".jpg";
            result.mimeType = "image/jpeg";
            result.title = result.fileName;
            formatted = item.caption;
        } else if (content instanceof TdApi.MessageAudio) {
            TdApi.MessageAudio item = (TdApi.MessageAudio)content;
            result.file = item.audio.audio;
            result.fileName = firstNonEmpty(item.audio.fileName, "audio_" + message.id + ".mp3");
            result.mimeType = firstNonEmpty(item.audio.mimeType, "audio/mpeg");
            result.title = firstNonEmpty(item.audio.title, result.fileName);
            formatted = item.caption;
        } else if (content instanceof TdApi.MessageAnimation) {
            TdApi.MessageAnimation item = (TdApi.MessageAnimation)content;
            result.file = item.animation.animation;
            result.fileName = firstNonEmpty(item.animation.fileName, "animation_" + message.id + ".mp4");
            result.mimeType = firstNonEmpty(item.animation.mimeType, "video/mp4");
            result.title = result.fileName;
            formatted = item.caption;
        } else if (content instanceof TdApi.MessageVoiceNote) {
            TdApi.MessageVoiceNote item = (TdApi.MessageVoiceNote)content;
            result.file = item.voiceNote.voice;
            result.fileName = "voice_" + message.id + ".ogg";
            result.mimeType = firstNonEmpty(item.voiceNote.mimeType, "audio/ogg");
            result.title = result.fileName;
            formatted = item.caption;
        } else if (content instanceof TdApi.MessageVideoNote) {
            TdApi.MessageVideoNote item = (TdApi.MessageVideoNote)content;
            result.file = item.videoNote.video;
            result.fileName = "video_note_" + message.id + ".mp4";
            result.mimeType = "video/mp4";
            result.title = result.fileName;
        } else if (content instanceof TdApi.MessageSticker) {
            TdApi.MessageSticker item = (TdApi.MessageSticker)content;
            result.file = item.sticker.sticker;
            result.fileName = "sticker_" + message.id + ".webp";
            result.mimeType = "image/webp";
            result.title = result.fileName;
        }

        result.fileName = TelegramUtils.sanitizeFileName(result.fileName);

        if (formatted != null) {
            result.text = formatted.text == null ? "" : formatted.text;
            result.urls = extractUrls(formatted);
        }

        if (result.title.isEmpty()) {
            if (result.file != null)
                result.title = result.fileName;
            else if (!result.text.isEmpty())
                result.title = result.text.length() > 80 ?
                        result.text.substring(0, 80) + "…" : result.text;
            else
                result.title = "Message";
        }

        return result;
    }

    @Nullable
    private static TdApi.PhotoSize largestPhoto(@NonNull TdApi.Photo photo)
    {
        if (photo.sizes == null || photo.sizes.length == 0)
            return null;
        TdApi.PhotoSize best = null;
        long bestSize = -1;
        for (TdApi.PhotoSize size : photo.sizes) {
            long value = size.photo == null ? 0 : Math.max(size.photo.size, size.photo.expectedSize);
            if (best == null || value > bestSize) {
                best = size;
                bestSize = value;
            }
        }
        return best;
    }

    @NonNull
    private static List<String> extractUrls(@NonNull TdApi.FormattedText text)
    {
        Set<String> result = new LinkedHashSet<>();
        String value = text.text == null ? "" : text.text;

        if (text.entities != null) {
            for (TdApi.TextEntity entity : text.entities) {
                if (entity.type instanceof TdApi.TextEntityTypeTextUrl) {
                    addUrl(result, ((TdApi.TextEntityTypeTextUrl)entity.type).url);
                } else if (entity.type instanceof TdApi.TextEntityTypeUrl) {
                    int start = Math.max(0, entity.offset);
                    int end = Math.min(value.length(), start + entity.length);
                    if (start < end)
                        addUrl(result, value.substring(start, end));
                }
            }
        }

        Matcher matcher = URL_PATTERN.matcher(value);
        while (matcher.find())
            addUrl(result, matcher.group());

        return new ArrayList<>(result);
    }

    private static void addUrl(@NonNull Set<String> result, @Nullable String url)
    {
        if (url == null)
            return;
        String value = url.trim();
        while (value.endsWith(".") || value.endsWith(",") || value.endsWith(")")
                || value.endsWith("]") || value.endsWith(";"))
            value = value.substring(0, value.length() - 1);
        if (value.toLowerCase(Locale.ROOT).startsWith("http://")
                || value.toLowerCase(Locale.ROOT).startsWith("https://"))
            result.add(value);
    }

    @NonNull
    private static String firstNonEmpty(@Nullable String value, @NonNull String fallback)
    {
        return value == null || value.trim().isEmpty() ? fallback : value;
    }
}
