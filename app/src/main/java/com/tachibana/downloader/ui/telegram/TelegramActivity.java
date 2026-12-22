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

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.tachibana.downloader.R;
import com.tachibana.downloader.core.RepositoryHelper;
import com.tachibana.downloader.core.model.DownloadEngine;
import com.tachibana.downloader.core.model.data.entity.DownloadInfo;
import com.tachibana.downloader.core.settings.SettingsRepository;
import com.tachibana.downloader.core.storage.DataRepository;
import com.tachibana.downloader.core.system.FileSystemFacade;
import com.tachibana.downloader.core.system.SystemFacadeHelper;
import com.tachibana.downloader.core.telegram.TelegramChatEntry;
import com.tachibana.downloader.core.telegram.TelegramClient;
import com.tachibana.downloader.core.telegram.TelegramSearchResult;
import com.tachibana.downloader.core.telegram.TelegramSessionBackup;
import com.tachibana.downloader.core.telegram.TelegramSessionStore;
import com.tachibana.downloader.core.telegram.TelegramUtils;
import com.tachibana.downloader.core.utils.Utils;

import org.drinkless.tdlib.TdApi;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import io.reactivex.Completable;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.CompositeDisposable;
import io.reactivex.schedulers.Schedulers;

public class TelegramActivity extends AppCompatActivity implements TelegramClient.Listener
{
    private static final String STATE_PENDING_LINK = "pending_link";

    private TelegramClient client;
    private TelegramSessionStore sessionStore;
    private DataRepository repo;
    private SettingsRepository pref;
    private FileSystemFacade fs;
    private DownloadEngine engine;
    private final CompositeDisposable disposables = new CompositeDisposable();

    private ScrollViewHolder loginHolder;
    private LinearLayout mainContainer;
    private TextView loginStatus;
    private TextView accountName;
    private LinearLayout searchRow;
    private LinearLayout chatsHeader;
    private RecyclerView chatList;
    private TextView chatsEmpty;
    private TabLayout chatTabs;
    private TextInputEditText searchInput;
    private Spinner searchFilter;
    private MaterialButton messageIdButton;
    private LinearLayout messagesHeader;
    private RecyclerView messageList;
    private TextView messagesTitle;
    private TextInputLayout codeLayout;
    private TextInputLayout passwordLayout;
    private TextInputEditText apiId;
    private TextInputEditText apiHash;
    private TextInputEditText phone;
    private TextInputEditText code;
    private TextInputEditText password;
    private MaterialButton loginButton;

    private TelegramChatAdapter chatAdapter;
    private TelegramMessageAdapter messageAdapter;
    private ActivityResultLauncher<Intent> exportSessionLauncher;
    private ActivityResultLauncher<Intent> importSessionLauncher;
    @Nullable
    private char[] pendingPassphrase;
    private boolean sessionMaintenance;

    private final List<TelegramChatEntry> allChats = new ArrayList<>();
    private long currentChatId;
    private String currentChatTitle;
    private boolean searchMode;
    private int currentTab;
    @Nullable
    private String pendingLink;

    private static class ScrollViewHolder
    {
        final View scroll;
        final TextInputLayout phoneLayout;

        ScrollViewHolder(@NonNull View root)
        {
            scroll = root.findViewById(R.id.login_scroll);
            phoneLayout = root.findViewById(R.id.phone_layout);
        }
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState)
    {
        setTheme(Utils.getAppTheme(getApplicationContext()));
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_telegram);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle(R.string.telegram);
        }

        sessionStore = new TelegramSessionStore(this);
        repo = RepositoryHelper.getDataRepository(getApplicationContext());
        pref = RepositoryHelper.getSettingsRepository(getApplicationContext());
        fs = SystemFacadeHelper.getFileSystemFacade(getApplicationContext());
        engine = DownloadEngine.getInstance(getApplicationContext());
        client = TelegramClient.getInstance(getApplicationContext());
        client.addListener(this);

        bindViews();
        setupLists();
        registerSessionLaunchers();

        if (savedInstanceState != null)
            pendingLink = savedInstanceState.getString(STATE_PENDING_LINK);

        if (sessionStore.hasCredentials()) {
            showLogin();
            setLoginStatus(getString(R.string.telegram_connect));
            client.start();
        } else {
            showLogin();
            setLoginStatus(getString(R.string.telegram_credentials_required));
        }

        handleIntent(getIntent());
    }

    private void bindViews()
    {
        View root = findViewById(android.R.id.content);
        loginHolder = new ScrollViewHolder(root);
        mainContainer = findViewById(R.id.main_container);
        loginStatus = findViewById(R.id.login_status);
        accountName = findViewById(R.id.account_name);
        searchRow = findViewById(R.id.search_row);
        chatsHeader = findViewById(R.id.chats_header);
        chatList = findViewById(R.id.chat_list);
        chatsEmpty = findViewById(R.id.chats_empty);
        chatTabs = findViewById(R.id.chat_tabs);
        searchInput = findViewById(R.id.search_input);
        searchFilter = findViewById(R.id.search_filter);
        messageIdButton = findViewById(R.id.message_id_button);
        messagesHeader = findViewById(R.id.messages_header);
        messageList = findViewById(R.id.message_list);
        messagesTitle = findViewById(R.id.messages_title);
        codeLayout = findViewById(R.id.code_layout);
        passwordLayout = findViewById(R.id.password_layout);
        apiId = findViewById(R.id.api_id);
        apiHash = findViewById(R.id.api_hash);
        phone = findViewById(R.id.phone);
        code = findViewById(R.id.code);
        password = findViewById(R.id.password);
        loginButton = findViewById(R.id.login_button);

        apiId.setText(sessionStore.getApiId() > 0 ? String.valueOf(sessionStore.getApiId()) : "");
        apiHash.setText(sessionStore.getApiHash() == null ? "" : sessionStore.getApiHash());

        loginButton.setOnClickListener(v -> onLoginButton());
        findViewById(R.id.refresh_button).setOnClickListener(v -> refresh());
        findViewById(R.id.back_button).setOnClickListener(v -> showChats());
        findViewById(R.id.logout_button).setOnClickListener(v -> confirmLogout());
        messageIdButton.setOnClickListener(v -> showMessageIdDialog());
        findViewById(R.id.search_button).setOnClickListener(v -> performSearch());
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performSearch();
                return true;
            }
            return false;
        });
        setupSearchFilter();
        chatTabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener()
        {
            @Override
            public void onTabSelected(TabLayout.Tab tab)
            {
                currentTab = tab.getPosition();
                if (searchMode)
                    showChats();
                else
                    filterChats();
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {}

            @Override
            public void onTabReselected(TabLayout.Tab tab) {}
        });
    }

    private void setupSearchFilter()
    {
        ArrayAdapter<CharSequence> adapter = ArrayAdapter.createFromResource(this,
                R.array.telegram_search_filters, android.R.layout.simple_spinner_item);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        searchFilter.setAdapter(adapter);
    }

    private void setupLists()
    {
        chatAdapter = new TelegramChatAdapter(this::openChat);
        chatList.setLayoutManager(new LinearLayoutManager(this));
        chatList.setAdapter(chatAdapter);

        messageAdapter = new TelegramMessageAdapter(new TelegramMessageAdapter.Listener()
        {
            @Override
            public void onDownload(@NonNull TelegramMessageItem item)
            {
                downloadTelegramFile(item);
            }

            @Override
            public void onUrl(@NonNull String url)
            {
                downloadUrl(url);
            }

            @Override
            public void onTelegramLink(@NonNull String url)
            {
                openTelegramLink(url);
            }
        });
        messageList.setLayoutManager(new LinearLayoutManager(this));
        messageList.setAdapter(messageAdapter);
    }

    private void onLoginButton()
    {
        if (!sessionStore.hasCredentials()) {
            String id = text(apiId);
            String hash = text(apiHash);
            int apiIdValue;
            try {
                apiIdValue = Integer.parseInt(id);
            } catch (NumberFormatException e) {
                setLoginStatus(getString(R.string.telegram_credentials_required));
                return;
            }
            if (apiIdValue <= 0 || TextUtils.isEmpty(hash)) {
                setLoginStatus(getString(R.string.telegram_credentials_required));
                return;
            }
            sessionStore.saveCredentials(apiIdValue, hash);
            setLoginStatus(getString(R.string.telegram_connect));
            client.start();
            return;
        }

        TdApi.AuthorizationState state = client.getAuthState();
        if (state instanceof TdApi.AuthorizationStateWaitPhoneNumber) {
            String value = text(phone);
            if (TextUtils.isEmpty(value)) {
                setLoginStatus(getString(R.string.telegram_phone_required));
                return;
            }
            setLoginStatus(getString(R.string.telegram_loading));
            client.setPhoneNumber(TelegramUtils.normalizePhone(value));
        } else if (state instanceof TdApi.AuthorizationStateWaitCode) {
            String value = text(code);
            if (TextUtils.isEmpty(value)) {
                setLoginStatus(getString(R.string.telegram_code_required));
                return;
            }
            setLoginStatus(getString(R.string.telegram_loading));
            client.checkCode(value.trim());
        } else if (state instanceof TdApi.AuthorizationStateWaitPassword) {
            String value = text(password);
            if (TextUtils.isEmpty(value)) {
                setLoginStatus(getString(R.string.telegram_password_required));
                return;
            }
            setLoginStatus(getString(R.string.telegram_loading));
            client.checkPassword(value);
        } else if (state instanceof TdApi.AuthorizationStateReady) {
            showMain();
        } else {
            setLoginStatus(getString(R.string.telegram_connect));
            client.start();
        }
    }

    private void registerSessionLaunchers()
    {
        exportSessionLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    char[] passphrase = pendingPassphrase;
                    pendingPassphrase = null;
                    if (result.getResultCode() != Activity.RESULT_OK ||
                            result.getData() == null || result.getData().getData() == null ||
                            passphrase == null) {
                        if (passphrase != null)
                            Arrays.fill(passphrase, '\0');
                        return;
                    }
                    exportSession(result.getData().getData(), passphrase);
                });
        importSessionLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    if (result.getResultCode() == Activity.RESULT_OK &&
                            result.getData() != null && result.getData().getData() != null)
                        showSessionPassphraseDialog(false, result.getData().getData());
                });
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu)
    {
        getMenuInflater().inflate(R.menu.telegram, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item)
    {
        int id = item.getItemId();
        if (id == android.R.id.home) {
            finish();
            return true;
        }
        if (id == R.id.export_session_menu) {
            showSessionPassphraseDialog(true, null);
            return true;
        }
        if (id == R.id.import_session_menu) {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            try {
                importSessionLauncher.launch(intent);
            } catch (ActivityNotFoundException e) {
                snackbar(getString(R.string.telegram_session_no_picker));
            }
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void showSessionPassphraseDialog(boolean export, @Nullable Uri uri)
    {
        View content = getLayoutInflater().inflate(R.layout.dialog_telegram_passphrase, null);
        TextInputEditText input = content.findViewById(R.id.session_passphrase);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(export ? R.string.telegram_export_session :
                        R.string.telegram_import_session)
                .setView(content)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String text = input.getText() == null ? "" :
                            input.getText().toString();
                    if (TextUtils.isEmpty(text)) {
                        input.setError(getString(R.string.telegram_session_passphrase_required));
                        return;
                    }
                    char[] passphrase = text.toCharArray();
                    dialog.dismiss();
                    if (export)
                        launchSessionExport(passphrase);
                    else if (uri != null)
                        importSession(uri, passphrase);
                }));
        dialog.show();
    }

    private void launchSessionExport(@NonNull char[] passphrase)
    {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/octet-stream");
        intent.putExtra(Intent.EXTRA_TITLE, "telegram-session.tgs");
        pendingPassphrase = passphrase;
        try {
            exportSessionLauncher.launch(intent);
        } catch (ActivityNotFoundException e) {
            pendingPassphrase = null;
            Arrays.fill(passphrase, '\0');
            snackbar(getString(R.string.telegram_session_no_picker));
        }
    }

    private void exportSession(@NonNull Uri uri, @NonNull char[] passphrase)
    {
        sessionMaintenance = true;
        client.closeForSessionChange(() -> disposables.add(
                Completable.fromAction(() -> {
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out == null)
                            throw new java.io.IOException("Unable to open output");
                        TelegramSessionBackup.export(out, sessionStore, passphrase);
                    } finally {
                        Arrays.fill(passphrase, '\0');
                    }
                }).subscribeOn(Schedulers.io())
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(() -> {
                            snackbar(getString(R.string.telegram_session_export_ok));
                            sessionMaintenance = false;
                            client.start();
                        }, error -> {
                            snackbar(getString(R.string.telegram_session_failed,
                                    String.valueOf(error.getMessage())));
                            sessionMaintenance = false;
                            client.start();
                        })));
    }

    private void importSession(@NonNull Uri uri, @NonNull char[] passphrase)
    {
        sessionMaintenance = true;
        client.closeForSessionChange(() -> disposables.add(
                Completable.fromAction(() -> {
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in == null)
                            throw new java.io.IOException("Unable to open input");
                        TelegramSessionBackup.importFrom(in, sessionStore, passphrase);
                    } finally {
                        Arrays.fill(passphrase, '\0');
                    }
                }).subscribeOn(Schedulers.io())
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(() -> {
                            showLogin();
                            setLoginStatus(getString(R.string.telegram_session_import_ok));
                            sessionMaintenance = false;
                            client.start();
                        }, error -> {
                            snackbar(getString(R.string.telegram_session_failed,
                                    String.valueOf(error.getMessage())));
                            sessionMaintenance = false;
                            client.start();
                        })));
    }

    private void openChat(@NonNull TelegramChatEntry entry)
    {
        openChat(entry.chat);
    }

    private void openChat(@NonNull TdApi.Chat chat)
    {
        currentChatId = chat.id;
        currentChatTitle = chat.title;
        showMessagesView(chat.title);
        client.loadMessages(chat.id);
    }

    private void openChatByIdentifier(@NonNull String reference)
    {
        if (TelegramUtils.isTelegramLink(reference)) {
            openTelegramLink(reference);
            return;
        }
        if (reference.startsWith("@")) {
            client.resolveChat(reference,
                    chat -> runOnUiThread(() -> openChat(chat)),
                    error -> runOnUiThread(() ->
                            snackbar(getString(R.string.telegram_chat_not_found))));
            return;
        }
        try {
            long chatId = Long.parseLong(reference);
            if (chatId > 0) {
                client.createPrivateChat(chatId,
                        chat -> runOnUiThread(() -> openChat(chat)),
                        error -> runOnUiThread(() ->
                                snackbar(getString(R.string.telegram_chat_not_found))));
            } else {
                client.resolveChat(reference,
                        chat -> runOnUiThread(() -> openChat(chat)),
                        error -> runOnUiThread(() ->
                                snackbar(getString(R.string.telegram_chat_not_found))));
            }
        } catch (NumberFormatException e) {
            snackbar(getString(R.string.telegram_chat_required));
        }
    }

    private void showMessagesView(@NonNull String title)
    {
        searchRow.setVisibility(View.GONE);
        chatsHeader.setVisibility(View.GONE);
        chatTabs.setVisibility(View.GONE);
        chatList.setVisibility(View.GONE);
        chatsEmpty.setVisibility(View.GONE);
        messagesHeader.setVisibility(View.VISIBLE);
        messageList.setVisibility(View.VISIBLE);
        messagesTitle.setText(title);
        messageAdapter.setMessages(new ArrayList<>());
    }

    private void showChats()
    {
        currentChatId = 0;
        currentChatTitle = null;
        searchMode = false;
        searchInput.setText("");
        messagesHeader.setVisibility(View.GONE);
        messageList.setVisibility(View.GONE);
        searchRow.setVisibility(View.VISIBLE);
        chatsHeader.setVisibility(View.VISIBLE);
        chatTabs.setVisibility(View.VISIBLE);
        chatList.setVisibility(View.VISIBLE);
        filterChats();
    }

    private void refresh()
    {
        if (!client.isReady())
            return;
        if (searchMode)
            performSearch();
        else {
            client.loadChats();
            if (currentChatId != 0)
                client.loadMessages(currentChatId);
        }
    }

    private void filterChats()
    {
        if (chatAdapter == null)
            return;
        List<TelegramChatEntry> filtered = new ArrayList<>();
        for (TelegramChatEntry entry : allChats) {
            boolean match;
            switch (currentTab) {
                case 1:
                    match = !entry.archived && entry.isPrivate() && !entry.bot;
                    break;
                case 2:
                    match = !entry.archived && entry.isChannel();
                    break;
                case 3:
                    match = !entry.archived && entry.isGroup();
                    break;
                case 4:
                    match = entry.archived;
                    break;
                case 5:
                    match = !entry.archived && entry.bot;
                    break;
                default:
                    match = true;
                    break;
            }
            if (match)
                filtered.add(entry);
        }
        chatAdapter.setChats(filtered);
        boolean empty = filtered.isEmpty();
        chatsEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        chatList.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void performSearch()
    {
        String query = text(searchInput);
        if (TextUtils.isEmpty(query) && searchFilter.getSelectedItemPosition() == 0) {
            showChats();
            return;
        }
        if (!client.isReady()) {
            snackbar(getString(R.string.telegram_connect));
            return;
        }
        searchMode = true;
        showMessagesView(getString(R.string.telegram_search_results, query));
        client.searchMessages(query, searchFilter.getSelectedItemPosition());
    }

    private void confirmLogout()
    {
        new AlertDialog.Builder(this)
                .setMessage(R.string.telegram_logout_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.telegram_logout, (dialog, which) -> {
                    setLoginStatus(getString(R.string.telegram_logout_done));
                    client.logout();
                    showLogin();
                })
                .show();
    }

    private void downloadTelegramFile(@NonNull TelegramMessageItem item)
    {
        TdApi.File file = item.extracted.file;
        if (file == null)
            return;
        String dir = pref.saveDownloadsIn();
        if (TextUtils.isEmpty(dir)) {
            snackbar(getString(R.string.telegram_missing_storage));
            return;
        }

        Uri dirUri = Uri.parse(dir);
        DownloadInfo info = new DownloadInfo(dirUri, "tg://file/" + file.id,
                fs.makeFilename(dirUri, item.extracted.fileName));
        info.engine = DownloadInfo.ENGINE_TELEGRAM;
        info.telegramFileId = file.id;
        info.telegramRemoteId = file.remote == null ? null : file.remote.id;
        info.telegramUniqueId = file.remote == null ? null : file.remote.uniqueId;
        info.telegramChatId = item.message.chatId;
        info.telegramMessageId = item.message.id;
        info.telegramPriority = 32;
        info.totalBytes = file.size > 0 ? file.size : file.expectedSize;
        info.mimeType = item.extracted.mimeType;
        String chatTitle = item.chatTitle != null ? item.chatTitle : currentChatTitle;
        info.description = TextUtils.isEmpty(chatTitle) ? "Telegram" : chatTitle;
        info.dateAdded = System.currentTimeMillis();
        info.unmeteredConnectionsOnly = pref.unmeteredConnectionsOnly();

        addDownload(info, item.extracted.fileName);
    }

    private void downloadUrl(@NonNull String url)
    {
        String dir = pref.saveDownloadsIn();
        if (TextUtils.isEmpty(dir)) {
            snackbar(getString(R.string.telegram_missing_storage));
            return;
        }
        Uri dirUri = Uri.parse(dir);
        String name = fs.makeFilename(dirUri, TelegramUtils.fileNameFromUrl(url));
        DownloadInfo info = new DownloadInfo(dirUri, url, name);
        info.engine = DownloadInfo.ENGINE_ARIA2;
        info.mimeType = "application/octet-stream";
        info.totalBytes = -1;
        info.hasMetadata = true;
        info.description = "Telegram link";
        info.dateAdded = System.currentTimeMillis();
        info.unmeteredConnectionsOnly = pref.unmeteredConnectionsOnly();

        addDownload(info, name);
    }

    private void addDownload(@NonNull DownloadInfo info, @NonNull String displayName)
    {
        disposables.add(Completable.fromAction(() -> repo.addInfo(info, new ArrayList<>()))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    engine.runDownload(info);
                    snackbar(getString(R.string.telegram_download_started, displayName));
                }, t -> snackbar(getString(R.string.telegram_download_failed,
                        t.getMessage() == null ? t.toString() : t.getMessage()))));
    }

    private void openTelegramLink(@NonNull String url)
    {
        if (!client.isReady()) {
            pendingLink = url;
            snackbar(getString(R.string.telegram_connect));
            return;
        }
        Uri tg = Uri.parse(url);
        if ("tg".equalsIgnoreCase(tg.getScheme())
                && "openmessage".equalsIgnoreCase(tg.getHost())) {
            String userId = tg.getQueryParameter("user_id");
            String messageId = tg.getQueryParameter("message_id");
            if (!TextUtils.isEmpty(userId) && !TextUtils.isEmpty(messageId)) {
                try {
                    openUserMessage(Long.parseLong(userId), messageId);
                    return;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        String link = TelegramUtils.toTmeLink(url);
        client.openMessageLink(link, info -> runOnUiThread(() -> {
            if (info.chatId == 0) {
                snackbar(getString(R.string.telegram_no_messages));
                return;
            }
            currentChatId = info.chatId;
            currentChatTitle = null;
            showMessagesView(getString(R.string.telegram_messages));
            client.loadMessages(info.chatId);
        }));
    }

    private void showMessageIdDialog()
    {
        View view = getLayoutInflater().inflate(R.layout.dialog_telegram_message_id, null);
        TextInputEditText chatReference = view.findViewById(R.id.chat_reference);
        TextInputEditText messageId = view.findViewById(R.id.message_id);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.telegram_by_id)
                .setView(view)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.telegram_open, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String chat = text(chatReference);
                    String message = text(messageId);
                    if (TextUtils.isEmpty(chat)) {
                        snackbar(getString(R.string.telegram_chat_required));
                        return;
                    }
                    dialog.dismiss();
                    if (TextUtils.isEmpty(message))
                        openChatByIdentifier(chat);
                    else
                        openMessageById(chat, message);
                }));
        dialog.show();
    }

    private void openMessageById(@NonNull String chatReference, @NonNull String messageId)
    {
        if (TelegramUtils.isTelegramLink(chatReference)) {
            openTelegramLink(chatReference);
            return;
        }
        if (chatReference.startsWith("@")) {
            client.resolveChat(chatReference,
                    chat -> runOnUiThread(() -> openMessage(chat.id, messageId, chat.title)),
                    error -> runOnUiThread(() ->
                            snackbar(getString(R.string.telegram_message_not_found))));
            return;
        }
        try {
            long chatId = Long.parseLong(chatReference);
            if (chatId > 0) {
                client.createPrivateChat(chatId,
                        chat -> runOnUiThread(() -> openMessage(chat.id, messageId, chat.title)),
                        error -> runOnUiThread(() -> openMessage(chatId, messageId,
                                getString(R.string.telegram_message_title, messageId))));
            } else {
                client.resolveChat(chatReference,
                        chat -> runOnUiThread(() -> openMessage(chat.id, messageId, chat.title)),
                        error -> runOnUiThread(() -> openMessage(chatId, messageId,
                                getString(R.string.telegram_message_title, messageId))));
            }
        } catch (NumberFormatException e) {
            snackbar(getString(R.string.telegram_chat_required));
        }
    }

    private void openUserMessage(long userId, @NonNull String messageId)
    {
        client.createPrivateChat(userId,
                chat -> runOnUiThread(() -> openMessage(chat.id, messageId, chat.title)),
                error -> runOnUiThread(() -> openMessage(userId, messageId,
                        getString(R.string.telegram_message_title, messageId))));
    }

    private void openMessage(long chatId, @NonNull String messageId, @NonNull String title)
    {
        long message;
        try {
            message = Long.parseLong(messageId);
        } catch (NumberFormatException e) {
            snackbar(getString(R.string.telegram_message_id_required));
            return;
        }
        currentChatId = chatId;
        currentChatTitle = title;
        showMessagesView(title);
        client.getMessage(chatId, message,
                msg -> runOnUiThread(() -> {
                    if (currentChatId != chatId)
                        return;
                    messageAdapter.setMessages(Collections.singletonList(msg));
                }),
                error -> runOnUiThread(() -> {
                    if (chatId > 0) {
                        long internalId = -1000000000000L - chatId;
                        if (internalId != chatId)
                            openMessage(internalId, messageId, title);
                        else
                            snackbar(getString(R.string.telegram_message_not_found));
                    } else {
                        snackbar(getString(R.string.telegram_message_not_found));
                    }
                }));
    }

    private void handleIntent(@Nullable Intent intent)
    {
        if (intent == null || intent.getData() == null)
            return;
        Uri data = intent.getData();
        String value = data.toString();
        if (TelegramUtils.isTelegramLink(value)) {
            pendingLink = value;
            if (client.isReady())
                openPendingLink();
        }
    }

    private void openPendingLink()
    {
        if (pendingLink == null)
            return;
        String link = pendingLink;
        pendingLink = null;
        openTelegramLink(link);
    }

    private void showLogin()
    {
        loginHolder.scroll.setVisibility(View.VISIBLE);
        mainContainer.setVisibility(View.GONE);
    }

    private void showMain()
    {
        loginHolder.scroll.setVisibility(View.GONE);
        mainContainer.setVisibility(View.VISIBLE);
        searchRow.setVisibility(View.VISIBLE);
        chatsHeader.setVisibility(View.VISIBLE);
        chatTabs.setVisibility(View.VISIBLE);
        chatList.setVisibility(View.VISIBLE);
        messagesHeader.setVisibility(View.GONE);
        messageList.setVisibility(View.GONE);
        currentChatId = 0;
        searchMode = false;
        searchInput.setText("");
        client.loadChats();
        openPendingLink();
    }

    private void setLoginStatus(@NonNull String text)
    {
        loginStatus.setText(text);
    }

    private void snackbar(@NonNull String text)
    {
        Snackbar.make(findViewById(android.R.id.content), text, Snackbar.LENGTH_LONG).show();
    }

    @NonNull
    private static String text(@NonNull TextView view)
    {
        return view.getText() == null ? "" : view.getText().toString().trim();
    }

    @Override
    public boolean onSupportNavigateUp()
    {
        finish();
        return true;
    }

    @Override
    protected void onNewIntent(Intent intent)
    {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState)
    {
        super.onSaveInstanceState(outState);
        if (pendingLink != null)
            outState.putString(STATE_PENDING_LINK, pendingLink);
    }

    @Override
    protected void onDestroy()
    {
        client.removeListener(this);
        disposables.clear();
        super.onDestroy();
    }

    @Override
    public void onAuthorizationState(@NonNull TdApi.AuthorizationState state)
    {
        if (state instanceof TdApi.AuthorizationStateWaitTdlibParameters) {
            showLogin();
            setLoginStatus(getString(R.string.telegram_connect));
            loginButton.setText(R.string.telegram_connect);
            loginButton.setEnabled(false);
        } else if (state instanceof TdApi.AuthorizationStateWaitPhoneNumber) {
            showLogin();
            loginHolder.phoneLayout.setVisibility(View.VISIBLE);
            codeLayout.setVisibility(View.GONE);
            passwordLayout.setVisibility(View.GONE);
            loginButton.setEnabled(true);
            loginButton.setText(R.string.telegram_send_code);
            setLoginStatus(getString(R.string.telegram_phone_required));
        } else if (state instanceof TdApi.AuthorizationStateWaitCode) {
            showLogin();
            loginHolder.phoneLayout.setVisibility(View.GONE);
            codeLayout.setVisibility(View.VISIBLE);
            passwordLayout.setVisibility(View.GONE);
            loginButton.setEnabled(true);
            loginButton.setText(R.string.telegram_verify_code);
            setLoginStatus(getString(R.string.telegram_code));
        } else if (state instanceof TdApi.AuthorizationStateWaitPassword) {
            showLogin();
            loginHolder.phoneLayout.setVisibility(View.GONE);
            codeLayout.setVisibility(View.GONE);
            passwordLayout.setVisibility(View.VISIBLE);
            loginButton.setEnabled(true);
            loginButton.setText(R.string.telegram_sign_in);
            setLoginStatus(getString(R.string.telegram_password_required));
        } else if (state instanceof TdApi.AuthorizationStateReady) {
            loginButton.setEnabled(true);
            showMain();
        } else if (state instanceof TdApi.AuthorizationStateClosed) {
            showLogin();
            if (sessionMaintenance) {
                setLoginStatus(getString(R.string.telegram_loading));
            } else {
                setLoginStatus(getString(R.string.telegram_logout_done));
                loginButton.setEnabled(true);
                loginButton.setText(R.string.telegram_save_credentials);
            }
        }
    }

    @Override
    public void onConnectionState(@NonNull TdApi.ConnectionState state)
    {
        if (client.isReady())
            return;
        if (state instanceof TdApi.ConnectionStateConnecting)
            setLoginStatus(getString(R.string.telegram_connect));
        else if (state instanceof TdApi.ConnectionStateWaitingForNetwork)
            setLoginStatus(getString(R.string.telegram_connect));
        else
            setLoginStatus(state.toString());
    }

    @Override
    public void onMe(@NonNull TdApi.User user)
    {
        String name = (user.firstName == null ? "" : user.firstName) +
                (user.lastName == null ? "" : " " + user.lastName);
        name = name.trim();
        if (TextUtils.isEmpty(name))
            name = user.phoneNumber == null ? getString(R.string.telegram_unknown) : user.phoneNumber;
        accountName.setText(name);
    }

    @Override
    public void onChats(@NonNull List<TelegramChatEntry> chats)
    {
        allChats.clear();
        allChats.addAll(chats);
        if (!searchMode)
            filterChats();
        if (chats.isEmpty())
            setLoginStatus(getString(R.string.telegram_no_chats));
    }

    @Override
    public void onSearchResults(@NonNull String query,
                                @NonNull List<TelegramSearchResult> results)
    {
        if (!searchMode)
            return;
        messageAdapter.setSearchResults(results);
        if (results.isEmpty())
            snackbar(getString(R.string.telegram_search_empty));
    }

    @Override
    public void onMessages(long chatId, @NonNull List<TdApi.Message> messages, boolean append)
    {
        if (chatId != currentChatId)
            return;
        if (append)
            messageAdapter.appendMessages(messages);
        else
            messageAdapter.setMessages(messages);
        if (messages.isEmpty() && !append)
            snackbar(getString(R.string.telegram_no_messages));
    }

    @Override
    public void onError(@NonNull String message)
    {
        if (mainContainer.getVisibility() == View.VISIBLE)
            snackbar(message);
        else
            setLoginStatus(message);
    }
}
