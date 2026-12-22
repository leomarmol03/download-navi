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

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.tachibana.downloader.BuildConfig;

import org.drinkless.tdlib.Client;
import org.drinkless.tdlib.TdApi;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Consumer;

/*
 * Single TDLib client for the application. TDLib keeps the Telegram session
 * in private storage, so the client must live longer than any activity.
 */
public final class TelegramClient
{
    private static final String TAG = TelegramClient.class.getSimpleName();

    private static volatile TelegramClient INSTANCE;

    public interface Listener
    {
        void onAuthorizationState(@NonNull TdApi.AuthorizationState state);
        void onConnectionState(@NonNull TdApi.ConnectionState state);
        void onMe(@NonNull TdApi.User user);
        void onChats(@NonNull List<TelegramChatEntry> chats);
        void onSearchResults(@NonNull String query, @NonNull List<TelegramSearchResult> results);
        void onMessages(long chatId, @NonNull List<TdApi.Message> messages, boolean append);
        void onError(@NonNull String message);
    }

    public interface FileListener
    {
        void onFile(@NonNull TdApi.File file);
    }

    private final Context appContext;
    private final TelegramSessionStore store;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Set<Listener> listeners = new CopyOnWriteArraySet<>();
    private final Set<FileListener> fileListeners = new CopyOnWriteArraySet<>();
    private final Map<Integer, TdApi.File> files = new ConcurrentHashMap<>();

    private volatile Client client;
    private volatile TdApi.AuthorizationState authState;
    private volatile TdApi.User me;
    private static final int CHAT_PAGE_SIZE = 100;
    private static final int MAX_CHAT_PAGES = 20;
    private static final int CHAT_FETCH_LIMIT = 1000;

    private volatile boolean starting;
    private volatile boolean paramsSent;
    private volatile boolean chatsLoading;
    private volatile boolean chatsLoaded;
    private volatile long currentChatId;
    @Nullable
    private volatile Runnable closeCallback;

    private final Runnable refreshChatsTask = this::loadChats;

    private TelegramClient(@NonNull Context context)
    {
        appContext = context.getApplicationContext();
        store = new TelegramSessionStore(appContext);
    }

    public static TelegramClient getInstance(@NonNull Context context)
    {
        if (INSTANCE == null) {
            synchronized (TelegramClient.class) {
                if (INSTANCE == null)
                    INSTANCE = new TelegramClient(context);
            }
        }
        return INSTANCE;
    }

    public boolean hasCredentials()
    {
        return store.hasCredentials();
    }

    public boolean isReady()
    {
        return authState instanceof TdApi.AuthorizationStateReady;
    }

    @Nullable
    public TdApi.AuthorizationState getAuthState()
    {
        return authState;
    }

    @Nullable
    public TdApi.User getMe()
    {
        return me;
    }

    public void addListener(@NonNull Listener listener)
    {
        listeners.add(listener);
        TdApi.AuthorizationState state = authState;
        TdApi.User user = me;
        if (state != null)
            mainHandler.post(() -> listener.onAuthorizationState(state));
        if (user != null)
            mainHandler.post(() -> listener.onMe(user));
    }

    public void removeListener(@NonNull Listener listener)
    {
        listeners.remove(listener);
    }

    public void addFileListener(@NonNull FileListener listener)
    {
        fileListeners.add(listener);
    }

    public void removeFileListener(@NonNull FileListener listener)
    {
        fileListeners.remove(listener);
    }

    public void start()
    {
        if (client != null || starting)
            return;
        if (!store.hasCredentials()) {
            notifyError("Telegram API ID/hash are missing");
            return;
        }

        starting = true;
        try {
            client = Client.create(this::onUpdate, this::onException, this::onException);
        } catch (Throwable t) {
            starting = false;
            notifyError("Unable to start TDLib: " + t.getMessage());
        }
    }

    public void setPhoneNumber(@NonNull String phoneNumber)
    {
        send(new TdApi.SetAuthenticationPhoneNumber(phoneNumber, null), null);
    }

    public void checkCode(@NonNull String code)
    {
        send(new TdApi.CheckAuthenticationCode(code), null);
    }

    public void checkPassword(@NonNull String password)
    {
        send(new TdApi.CheckAuthenticationPassword(password), null);
    }

    public void logout()
    {
        send(new TdApi.LogOut(), null);
    }

    public void closeForSessionChange(@NonNull Runnable onClosed)
    {
        if (client == null) {
            mainHandler.post(onClosed);
            return;
        }
        closeCallback = onClosed;
        send(new TdApi.Close(), ok -> {}, error -> {
            Runnable callback = closeCallback;
            closeCallback = null;
            if (callback != null)
                mainHandler.post(callback);
        });
    }

    public void loadChats()
    {
        if (!isReady() || chatsLoading)
            return;
        if (chatsLoaded) {
            fetchChats();
            return;
        }
        chatsLoading = true;
        loadChatPages(new TdApi.ChatListMain(), 0, () ->
                loadChatPages(new TdApi.ChatListArchive(), 0, () -> {
                    chatsLoaded = true;
                    chatsLoading = false;
                    fetchChats();
                }));
    }

    private void loadChatPages(@NonNull TdApi.ChatList chatList, int page,
                               @NonNull Runnable done)
    {
        if (page >= MAX_CHAT_PAGES) {
            done.run();
            return;
        }
        send(new TdApi.LoadChats(chatList, CHAT_PAGE_SIZE),
                ok -> loadChatPages(chatList, page + 1, done),
                error -> done.run());
    }

    private void fetchChats()
    {
        send(new TdApi.GetChats(new TdApi.ChatListMain(), CHAT_FETCH_LIMIT), main -> {
            send(new TdApi.GetChats(new TdApi.ChatListArchive(), CHAT_FETCH_LIMIT),
                    archive -> loadChatLists(main.chatIds, archive.chatIds),
                    error -> loadChatLists(main.chatIds, null));
        }, error -> notifyError(errorMessage(error)));
    }

    private void loadChatLists(@Nullable long[] mainIds, @Nullable long[] archiveIds)
    {
        LinkedHashMap<Long, Boolean> ids = new LinkedHashMap<>();
        addChatIds(ids, mainIds, false);
        addChatIds(ids, archiveIds, true);
        if (ids.isEmpty()) {
            mainHandler.post(() -> notifyChats(Collections.emptyList()));
            return;
        }

        List<TelegramChatEntry> result =
                Collections.synchronizedList(new ArrayList<>());
        int[] remaining = {ids.size()};
        for (Map.Entry<Long, Boolean> entry : ids.entrySet()) {
            send(new TdApi.GetChat(entry.getKey()),
                    chat -> resolveChatType(chat, entry.getValue(), result, remaining),
                    error -> completeChat(null, result, remaining));
        }
    }

    private static void addChatIds(@NonNull Map<Long, Boolean> ids,
                                   @Nullable long[] values, boolean archived)
    {
        if (values == null)
            return;
        for (long id : values) {
            if (!ids.containsKey(id))
                ids.put(id, archived);
        }
    }

    private void resolveChatType(@NonNull TdApi.Chat chat, boolean archived,
                                 @NonNull List<TelegramChatEntry> result,
                                 @NonNull int[] remaining)
    {
        if (chat.type instanceof TdApi.ChatTypePrivate) {
            long userId = ((TdApi.ChatTypePrivate)chat.type).userId;
            send(new TdApi.GetUser(userId),
                    user -> completeChat(new TelegramChatEntry(chat, archived,
                            user.type instanceof TdApi.UserTypeBot), result, remaining),
                    error -> completeChat(new TelegramChatEntry(chat, archived, false),
                            result, remaining));
        } else {
            completeChat(new TelegramChatEntry(chat, archived, false), result, remaining);
        }
    }

    private void completeChat(@Nullable TelegramChatEntry entry,
                              @NonNull List<TelegramChatEntry> result,
                              @NonNull int[] remaining)
    {
        if (entry != null)
            result.add(entry);
        if (--remaining[0] == 0) {
            List<TelegramChatEntry> copy = new ArrayList<>(result);
            mainHandler.post(() -> notifyChats(copy));
        }
    }

    public void searchMessages(@NonNull String query, int filterType)
    {
        if (!isReady())
            return;
        String value = query.trim();
        if (value.isEmpty() && filterType == 0) {
            mainHandler.post(() -> notifySearchResults("", Collections.emptyList()));
            return;
        }

        send(new TdApi.SearchMessages(null, value, "", 100, searchFilter(filterType),
                        null, 0, 0), found -> {
                    TdApi.Message[] messages = found.messages == null ?
                            new TdApi.Message[0] : found.messages;
                    if (messages.length == 0) {
                        mainHandler.post(() ->
                                notifySearchResults(value, Collections.emptyList()));
                        return;
                    }

                    LinkedHashSet<Long> chatIds = new LinkedHashSet<>();
                    for (TdApi.Message message : messages)
                        chatIds.add(message.chatId);

                    Map<Long, String> titles = new ConcurrentHashMap<>();
                    int[] remaining = {chatIds.size()};
                    for (long chatId : chatIds) {
                        send(new TdApi.GetChat(chatId),
                                chat -> {
                                    titles.put(chatId, chat.title);
                                    if (--remaining[0] == 0)
                                        emitSearch(value, messages, titles);
                                },
                                error -> {
                                    titles.put(chatId, "Chat " + chatId);
                                    if (--remaining[0] == 0)
                                        emitSearch(value, messages, titles);
                                });
                    }
                }, error -> notifyError(errorMessage(error)));
    }

    private void emitSearch(@NonNull String query, @NonNull TdApi.Message[] messages,
                            @NonNull Map<Long, String> titles)
    {
        List<TelegramSearchResult> result = new ArrayList<>();
        for (TdApi.Message message : messages) {
            String title = titles.get(message.chatId);
            result.add(new TelegramSearchResult(message,
                    title == null ? "Chat " + message.chatId : title));
        }
        mainHandler.post(() -> notifySearchResults(query, result));
    }

    @NonNull
    private static TdApi.SearchMessagesFilter searchFilter(int type)
    {
        switch (type) {
            case 1:
                return new TdApi.SearchMessagesFilterDocument();
            case 2:
                return new TdApi.SearchMessagesFilterPhoto();
            case 3:
                return new TdApi.SearchMessagesFilterVideo();
            case 4:
                return new TdApi.SearchMessagesFilterAudio();
            default:
                return new TdApi.SearchMessagesFilterEmpty();
        }
    }

    public void getMessage(long chatId, long messageId,
                           @NonNull Consumer<TdApi.Message> onSuccess,
                           @Nullable Consumer<Throwable> onError)
    {
        send(new TdApi.GetMessage(chatId, messageId), onSuccess, onError);
    }

    public void createPrivateChat(long userId,
                                  @NonNull Consumer<TdApi.Chat> onSuccess,
                                  @Nullable Consumer<Throwable> onError)
    {
        send(new TdApi.CreatePrivateChat(userId, false), onSuccess, onError);
    }

    public void resolveChat(@NonNull String reference,
                            @NonNull Consumer<TdApi.Chat> onSuccess,
                            @Nullable Consumer<Throwable> onError)
    {
        String value = reference.trim();
        if (value.startsWith("@")) {
            send(new TdApi.SearchPublicChat(value.substring(1)), onSuccess, onError);
            return;
        }
        try {
            long chatId = Long.parseLong(value);
            send(new TdApi.GetChat(chatId), onSuccess, onError);
        } catch (NumberFormatException e) {
            if (onError != null)
                onError.accept(e);
        }
    }

    public void loadMessages(long chatId)
    {
        currentChatId = chatId;
        send(new TdApi.GetChatHistory(chatId, 0, 0, 50, false), messages -> {
            List<TdApi.Message> list = messages.messages == null ?
                    Collections.emptyList() : Arrays.asList(messages.messages);
            mainHandler.post(() -> notifyMessages(chatId, list, false));
        });
    }

    public void loadMoreMessages(long chatId, long fromMessageId)
    {
        currentChatId = chatId;
        send(new TdApi.GetChatHistory(chatId, fromMessageId, 0, 50, false), messages -> {
            List<TdApi.Message> list = messages.messages == null ?
                    Collections.emptyList() : Arrays.asList(messages.messages);
            mainHandler.post(() -> notifyMessages(chatId, list, true));
        });
    }

    public void openMessageLink(@NonNull String url, @Nullable Consumer<TdApi.MessageLinkInfo> callback)
    {
        send(new TdApi.GetMessageLinkInfo(url), info -> {
            if (callback != null)
                callback.accept(info);
            if (info.message != null) {
                currentChatId = info.chatId;
                loadMessages(info.chatId);
            }
        });
    }

    public void downloadFile(int fileId, int priority)
    {
        send(new TdApi.DownloadFile(fileId, Math.max(1, Math.min(32, priority)),
                0, 0, false), file -> {
            if (file != null)
                onFileUpdate(file);
        });
    }

    public void cancelDownloadFile(int fileId)
    {
        send(new TdApi.CancelDownloadFile(fileId, false), null);
    }

    public void deleteFile(int fileId)
    {
        files.remove(fileId);
        send(new TdApi.DeleteFile(fileId), null);
    }

    @Nullable
    public TdApi.File getCachedFile(int fileId)
    {
        return files.get(fileId);
    }

    private void onUpdate(TdApi.Object object)
    {
        if (object instanceof TdApi.UpdateAuthorizationState) {
            TdApi.AuthorizationState state =
                    ((TdApi.UpdateAuthorizationState)object).authorizationState;
            authState = state;
            if (state instanceof TdApi.AuthorizationStateWaitTdlibParameters) {
                sendTdlibParameters();
            } else if (state instanceof TdApi.AuthorizationStateReady) {
                mainHandler.post(() -> {
                    loadChats();
                    send(new TdApi.GetMe(), user -> {
                        me = user;
                        mainHandler.post(() -> notifyMe(user));
                    });
                });
            } else if (state instanceof TdApi.AuthorizationStateClosed) {
                Runnable callback = closeCallback;
                closeCallback = null;
                client = null;
                starting = false;
                paramsSent = false;
                chatsLoading = false;
                chatsLoaded = false;
                if (callback != null) {
                    mainHandler.post(callback);
                } else {
                    store.clear();
                }
            } else if (state instanceof TdApi.AuthorizationStateWaitPhoneNumber) {
                chatsLoading = false;
                chatsLoaded = false;
            }
            mainHandler.post(() -> notifyAuthState(state));

        } else if (object instanceof TdApi.UpdateConnectionState) {
            TdApi.ConnectionState state = ((TdApi.UpdateConnectionState)object).state;
            mainHandler.post(() -> notifyConnectionState(state));

        } else if (object instanceof TdApi.UpdateFile) {
            onFileUpdate(((TdApi.UpdateFile)object).file);

        } else if (object instanceof TdApi.UpdateUser) {
            TdApi.User user = ((TdApi.UpdateUser)object).user;
            if (me != null && user.id == me.id) {
                me = user;
                mainHandler.post(() -> notifyMe(user));
            }

        } else if (object instanceof TdApi.UpdateNewChat
                || object instanceof TdApi.UpdateChatTitle
                || object instanceof TdApi.UpdateChatPosition
                || object instanceof TdApi.UpdateChatLastMessage
                || object instanceof TdApi.UpdateDeleteMessages
                || object instanceof TdApi.UpdateNewMessage
                || object instanceof TdApi.UpdateMessageContent
                || object instanceof TdApi.UpdateMessageEdited) {
            scheduleChatsRefresh();
            if (currentChatId != 0)
                scheduleMessagesRefresh();
        }
    }

    private void sendTdlibParameters()
    {
        if (paramsSent)
            return;
        paramsSent = true;

        TdApi.SetTdlibParameters params = new TdApi.SetTdlibParameters(
                false,
                store.getDatabaseDir().getAbsolutePath(),
                store.getFilesDir().getAbsolutePath(),
                store.getDatabaseKey(),
                true,
                true,
                true,
                false,
                store.getApiId(),
                store.getApiHash(),
                Locale.getDefault().getLanguage(),
                Build.MODEL == null ? "Android" : Build.MODEL,
                Build.VERSION.RELEASE == null ? "" : Build.VERSION.RELEASE,
                BuildConfig.VERSION_NAME);
        send(params, null);
    }

    private void onFileUpdate(@NonNull TdApi.File file)
    {
        files.put(file.id, file);
        for (FileListener listener : fileListeners) {
            try {
                listener.onFile(file);
            } catch (Throwable t) {
                Log.e(TAG, "File listener failed", t);
            }
        }
    }

    private void scheduleChatsRefresh()
    {
        mainHandler.removeCallbacks(refreshChatsTask);
        mainHandler.postDelayed(refreshChatsTask, 600);
    }

    private void scheduleMessagesRefresh()
    {
        long chatId = currentChatId;
        mainHandler.postDelayed(() -> {
            if (currentChatId == chatId)
                loadMessages(chatId);
        }, 700);
    }

    private <T extends TdApi.Object> void send(@NonNull TdApi.Function<T> function,
                                               @Nullable Consumer<T> onSuccess)
    {
        send(function, onSuccess, null);
    }

    private <T extends TdApi.Object> void send(@NonNull TdApi.Function<T> function,
                                               @Nullable Consumer<T> onSuccess,
                                               @Nullable Consumer<Throwable> onError)
    {
        Client c = client;
        if (c == null) {
            if (onError != null)
                onError.accept(new IllegalStateException("Telegram client is not started"));
            return;
        }
        c.send(function, object -> {
            if (object instanceof TdApi.Error) {
                String message = ((TdApi.Error)object).message;
                if (onError != null)
                    onError.accept(new IllegalStateException(message));
                else
                    notifyError(message);
                return;
            }
            if (onSuccess != null) {
                //noinspection unchecked
                onSuccess.accept((T)object);
            }
        });
    }

    private void onException(Throwable t)
    {
        Log.e(TAG, "TDLib error", t);
        notifyError(errorMessage(t));
    }

    @NonNull
    private static String errorMessage(@Nullable Throwable t)
    {
        if (t == null)
            return "Telegram error";
        return t.getMessage() == null ? t.toString() : t.getMessage();
    }

    private void notifyAuthState(@NonNull TdApi.AuthorizationState state)
    {
        for (Listener listener : listeners)
            listener.onAuthorizationState(state);
    }

    private void notifyConnectionState(@NonNull TdApi.ConnectionState state)
    {
        for (Listener listener : listeners)
            listener.onConnectionState(state);
    }

    private void notifyMe(@NonNull TdApi.User user)
    {
        for (Listener listener : listeners)
            listener.onMe(user);
    }

    private void notifyChats(@NonNull List<TelegramChatEntry> chats)
    {
        for (Listener listener : listeners)
            listener.onChats(chats);
    }

    private void notifySearchResults(@NonNull String query,
                                     @NonNull List<TelegramSearchResult> results)
    {
        for (Listener listener : listeners)
            listener.onSearchResults(query, results);
    }

    private void notifyMessages(long chatId, @NonNull List<TdApi.Message> messages, boolean append)
    {
        for (Listener listener : listeners)
            listener.onMessages(chatId, messages, append);
    }

    private void notifyError(@NonNull String message)
    {
        mainHandler.post(() -> {
            for (Listener listener : listeners)
                listener.onError(message);
        });
    }
}
