/*
 * Copyright (C) 2020-2021 Tachibana General Laboratories, LLC
 * Copyright (C) 2020-2021 Yaroslav Pronin <proninyaroslav@mail.ru>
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

package com.tachibana.downloader.ui.browser;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewDatabase;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.view.menu.MenuBuilder;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.databinding.DataBindingUtil;
import androidx.lifecycle.ViewModelProvider;

import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.tachibana.downloader.R;
import com.tachibana.downloader.core.model.data.entity.BrowserBookmark;
import com.tachibana.downloader.core.utils.Utils;
import com.tachibana.downloader.databinding.ActivityBrowserBottomAppBarBinding;
import com.tachibana.downloader.databinding.ActivityBrowserTopAppBarBinding;
import com.tachibana.downloader.ui.FragmentCallback;
import com.tachibana.downloader.ui.SendTextToClipboard;
import com.tachibana.downloader.ui.adddownload.AddDownloadActivity;
import com.tachibana.downloader.ui.adddownload.AddInitParams;
import com.tachibana.downloader.ui.browser.bookmarks.BrowserBookmarksActivity;
import com.tachibana.downloader.ui.browser.bookmarks.EditBookmarkActivity;
import com.tachibana.downloader.ui.main.MainActivity;
import com.tachibana.downloader.ui.settings.SettingsActivity;

import net.yslibrary.android.keyboardvisibilityevent.KeyboardVisibilityEvent;

import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.CompositeDisposable;
import io.reactivex.schedulers.Schedulers;

/*
 * A simple, WebView-based browser
 */

public class BrowserActivity extends AppCompatActivity
    implements FragmentCallback
{
    @SuppressWarnings("unused")
    private static final String TAG = BrowserActivity.class.getSimpleName();

    private static final String TAG_DOUBLE_BACK_PRESSED = "double_back_pressed";
    private static final String TAG_IS_CURRENT_PAGE_BOOKMARKED = "is_current_page_bookmarked";
    private static final String TAG_CONTEXT_MENU_DIALOG = "context_menu_dialog";

    private BrowserViewModel viewModel;
    private WebView webView;
    private TextInputLayout addressLayout;
    private TextInputEditText addressInput;
    private CoordinatorLayout coordinatorLayout;
    private boolean doubleBackPressed = false;
    private boolean hideMenuButtons = false;
    private boolean isCurrentPageBookmarked = false;
    private final CompositeDisposable disposables = new CompositeDisposable();
    @Nullable
    private ValueCallback<Uri[]> fileChooserCallback;
    private ActivityResultLauncher<Intent> fileChooserLauncher;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState)
    {
        if (!Utils.isWebViewAvailable(this)) {
            Toast.makeText(getApplicationContext(),
                    R.string.webview_is_required,
                    Toast.LENGTH_SHORT)
                    .show();
            finish();
        }

        setTheme(Utils.getAppTheme(getApplicationContext()));
        super.onCreate(savedInstanceState);

        viewModel = new ViewModelProvider(this).get(BrowserViewModel.class);
        viewModel.observeUrlFetchState().observe(this, this::handleUrlFetchState);
        fileChooserLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    Uri[] uris = WebChromeClient.FileChooserParams.parseResult(
                            result.getResultCode(), result.getData());
                    if (fileChooserCallback != null)
                        fileChooserCallback.onReceiveValue(uris);
                    fileChooserCallback = null;
                });
        viewModel.setFileChooserHandler(this::showFileChooser);

        initView();
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null)
            actionBar.setDisplayShowTitleEnabled(false);
        initAddressBar();
        initWebView();

        if (savedInstanceState != null) {
            doubleBackPressed = savedInstanceState.getBoolean(TAG_DOUBLE_BACK_PRESSED);
            isCurrentPageBookmarked = savedInstanceState.getBoolean(TAG_IS_CURRENT_PAGE_BOOKMARKED);
            webView.restoreState(savedInstanceState);
        } else {
            String url = getUrlFromIntent();
            if (url != null) {
                viewModel.url.set(url);
                viewModel.loadUrl(webView);
            } else {
                viewModel.loadStartPage(webView);
            }
        }
    }

    @Override
    protected void onStop()
    {
        super.onStop();

        disposables.clear();
    }

    @Override
    protected void onStart()
    {
        super.onStart();

        observeDownloadRequests();
    }

    private void observeDownloadRequests()
    {
        disposables.add(viewModel.observeDownloadRequests()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((request) -> {
                    viewModel.stopLoading(webView);
                    showAddDownloadDialog(request);
                }));
    }

    private void showAddDownloadDialog(BrowserViewModel.DownloadRequest request)
    {
        if (request == null || request.getUrl() == null)
            return;

        AddInitParams initParams = new AddInitParams();
        initParams.url = request.getUrl();
        initParams.userAgent = request.getUserAgent();
        initParams.mimeType = request.getMimeType();
        initParams.cookie = request.getCookie();
        initParams.referer = viewModel.url.get();

        Intent i = new Intent(this, AddDownloadActivity.class);
        i.putExtra(AddDownloadActivity.TAG_INIT_PARAMS, initParams);
        startActivityForResult(i, 0);
    }

    private void showAddDownloadDialog(String url)
    {
        if (url == null)
            return;

        AddInitParams initParams = new AddInitParams();
        initParams.url = url;
        try {
            initParams.cookie = CookieManager.getInstance().getCookie(url);
        } catch (Exception e) {
            Log.w(TAG, "Unable to read cookies: " + e.getMessage());
        }
        initParams.referer = viewModel.url.get();

        Intent i = new Intent(this, AddDownloadActivity.class);
        i.putExtra(AddDownloadActivity.TAG_INIT_PARAMS, initParams);
        startActivityForResult(i, 0);
    }

    private void handleUrlFetchState(BrowserViewModel.UrlFetchState fetchState)
    {
        isCurrentPageBookmarked = false;
        invalidateOptionsMenu();
        if (fetchState == BrowserViewModel.UrlFetchState.PAGE_FINISHED) {
            checkIsCurrentPageBookmarked();
        }
    }

    private void checkIsCurrentPageBookmarked()
    {
        disposables.add(viewModel.isCurrentPageBookmarked()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((isBookmarked) -> {
                            isCurrentPageBookmarked = isBookmarked;
                            invalidateOptionsMenu();
                        },
                        (e) -> {
                            isCurrentPageBookmarked = false;
                            invalidateOptionsMenu();
                        })
        );
    }

    private String getUrlFromIntent()
    {
        Intent i = getIntent();
        if (i != null) {
            if (i.getData() != null)
                return i.getData().toString();
            else
                return i.getStringExtra(Intent.EXTRA_TEXT);
        }

        return null;
    }

    private void showFileChooser(@NonNull ValueCallback<Uri[]> callback,
                                 @NonNull WebChromeClient.FileChooserParams params)
    {
        if (fileChooserCallback != null)
            fileChooserCallback.onReceiveValue(null);
        fileChooserCallback = callback;
        try {
            fileChooserLauncher.launch(params.createIntent());
        } catch (Exception e) {
            fileChooserCallback = null;
            callback.onReceiveValue(null);
        }
    }

    private void initView()
    {
        if (viewModel.pref.browserBottomAddressBar()) {
            ActivityBrowserBottomAppBarBinding binding =
                    DataBindingUtil.setContentView(this, R.layout.activity_browser_bottom_app_bar);
            binding.setLifecycleOwner(this);
            binding.setViewModel(viewModel);
            setSupportActionBar(binding.toolbar); // change this to toolbar instead of bottomBar
            webView = binding.webView;
            addressLayout = binding.addressBar.addressLayout;
            addressInput = binding.addressBar.addressInput;
            coordinatorLayout = binding.coordinatorLayout;

        } else {
            ActivityBrowserTopAppBarBinding binding =
                    DataBindingUtil.setContentView(this, R.layout.activity_browser_top_app_bar);
            binding.setLifecycleOwner(this);
            binding.setViewModel(viewModel);
            setSupportActionBar(binding.toolbar);
            webView = binding.webView;
            addressLayout = binding.addressBar.addressLayout;
            addressInput = binding.addressBar.addressInput;
            coordinatorLayout = binding.coordinatorLayout;
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState)
    {
        outState.putBoolean(TAG_DOUBLE_BACK_PRESSED, doubleBackPressed);
        outState.putBoolean(TAG_IS_CURRENT_PAGE_BOOKMARKED, isCurrentPageBookmarked);
        webView.saveState(outState);

        super.onSaveInstanceState(outState);
    }

    private void initWebView()
    {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.LOLLIPOP_MR1) {
            webView.setAnimationCacheEnabled(false);
            webView.setAlwaysDrawnWithCacheEnabled(false);
        }
        webView.setBackgroundColor(Color.TRANSPARENT);
        webView.setLongClickable(true);
        webView.setOnLongClickListener((v) -> {
            WebView.HitTestResult result = webView.getHitTestResult();
            switch (result.getType()) {
                case WebView.HitTestResult.SRC_ANCHOR_TYPE:
                case WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE:
                case WebView.HitTestResult.IMAGE_TYPE:
                    String url = result.getExtra();
                    if (url != null)
                        showContextMenu(url);
                    return true;
                default:
                    return false;
            }
        });
        viewModel.initWebView(webView);
    }

    private void initAddressBar()
    {
        KeyboardVisibilityEvent.setEventListener(this, this, (isOpen) -> {
            if (!isOpen)
                addressLayout.clearFocus();
        });

        addressLayout.setEndIconOnClickListener((v) -> viewModel.url.set(""));
        toggleClearButton(false);

        addressInput.setOnFocusChangeListener((v, hasFocus) -> {
            /* Move to the beginning of the address bar after keyboard hiding */
            if (!hasFocus)
                addressInput.setSelection(0);
            toggleMenuButtons(hasFocus);
            toggleClearButton(hasFocus && !TextUtils.isEmpty(viewModel.url.get()));
        });

        addressInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override
            public void afterTextChanged(Editable s)
            {
                toggleClearButton(s.length() > 0 && addressInput.hasFocus());
            }
        });

        addressInput.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_ENTER) {
                addressLayout.clearFocus();
                hideKeyboard();
                viewModel.loadUrl(webView);

                return true;
            }
            return false;
        });
    }

    private void toggleClearButton(boolean show)
    {
        addressLayout.setEndIconVisible(show);
    }

    private void toggleMenuButtons(boolean hide)
    {
        hideMenuButtons = hide;
        invalidateOptionsMenu();
    }

    private void hideKeyboard()
    {
        InputMethodManager imm = (InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(addressInput.getWindowToken(), 0);
    }

    private void showContextMenu(String url)
    {
        BrowserContextMenuDialog dialog = BrowserContextMenuDialog.newInstance(url);
        dialog.show(getSupportFragmentManager(), TAG_CONTEXT_MENU_DIALOG);
    }

    @Override
    public void fragmentFinished(Intent intent, ResultCode code)
    {
        if (code != ResultCode.OK)
            return;

        String action = intent.getAction();
        if (action == null)
            return;

        String url = intent.getStringExtra(BrowserContextMenuDialog.TAG_URL);
        switch (action) {
            case BrowserContextMenuDialog.TAG_ACTION_SHARE:
                makeShareDialog(url);
                break;
            case BrowserContextMenuDialog.TAG_ACTION_DOWNLOAD:
                showAddDownloadDialog(url);
                break;
            case BrowserContextMenuDialog.TAG_ACTION_COPY:
                showCopyToClipboardDialog(url);
                break;
        }
    }

    @SuppressLint("RestrictedApi")
    @Override
    public boolean onCreateOptionsMenu(Menu menu)
    {
        if (hideMenuButtons)
            return false;

        getMenuInflater().inflate(R.menu.browser, menu);

        if (menu instanceof MenuBuilder){
            MenuBuilder menuBuilder = (MenuBuilder)menu;
            menuBuilder.setOptionalIconsVisible(true);
        }

        return true;
    }

    // fix the error crashing on searchbar input clicked it crashes 
    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        BrowserViewModel.UrlFetchState state = viewModel.observeUrlFetchState().getValue();

        MenuItem refresh = menu.findItem(R.id.refresh_menu);
        MenuItem stop = menu.findItem(R.id.stop_menu);
        if (refresh != null && stop != null) {
            boolean fetching = state == BrowserViewModel.UrlFetchState.FETCHING ||
                    state == BrowserViewModel.UrlFetchState.PAGE_STARTED;
            refresh.setVisible(!fetching);
            stop.setVisible(!fetching);
        }

        MenuItem forward = menu.findItem(R.id.forward_menu);
        if (forward != null) {
            forward.setVisible(webView.canGoForward());
        }

        MenuItem desktopVersion = menu.findItem(R.id.desktop_version_menu);
        if (desktopVersion != null) {
            desktopVersion.setChecked(viewModel.isDesktopMode());
        }

        MenuItem addBookmark = menu.findItem(R.id.add_bookmark_menu);
        MenuItem editBookmark = menu.findItem(R.id.edit_bookmark_menu);
        if (addBookmark != null && editBookmark != null) {
            addBookmark.setVisible(!isCurrentPageBookmarked);
            editBookmark.setVisible(isCurrentPageBookmarked);
        }

        return true;
    }

    // edited for go measure nothing wrong with it 
    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int itemId = item.getItemId();
        if (itemId == R.id.forward_menu) {
            if (webView.canGoForward())
                webView.goForward();
        } else if (itemId == R.id.stop_menu) {
            viewModel.stopLoading(webView);
        } else if (itemId == R.id.refresh_menu) {
            webView.reload();
        } else if (itemId == R.id.share_menu) {
            makeShareDialog(viewModel.url.get());
        } else if (itemId == R.id.settings_menu) {
            showSettings();
        } else if (itemId == R.id.desktop_version_menu) {
            item.setChecked(!item.isChecked());
            viewModel.enableDesktopMode(webView, item.isChecked());
            webView.reload();
        } else if (itemId == R.id.bookmarks_menu) {
            showBookmarks();
        } else if (itemId == R.id.add_bookmark_menu) {
            addBookmark();
        } else if (itemId == R.id.edit_bookmark_menu) {
            disposables.add(viewModel.getBookmarkForCurrentPage()
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(this::showEditBookmarkDialog,
                            (e) -> Log.e(TAG, Log.getStackTraceString(e)))
            );
        } else if (itemId == R.id.close_menu) {
            finish();
        } else if (itemId == R.id.start_page_menu) {
            viewModel.loadStartPage(webView);
        } else if (itemId == R.id.downloads_menu) {
            startActivity(new Intent(this, MainActivity.class));
        } else if (itemId == R.id.find_in_page_menu) {
            showFindInPageDialog();
        } else if (itemId == R.id.webview_info_menu) {
            showWebViewInfo();
        } else if (itemId == R.id.export_cookies_menu) {
            exportCookies();
        } else if (itemId == R.id.import_cookies_menu) {
            importCookies();
        } else if (itemId == R.id.clear_data_menu) {
            clearBrowsingData();
        }

        return true;
    }

    private void showFindInPageDialog()
    {
        EditText input = new EditText(this);
        input.setHint(R.string.browser_find_hint);

        new AlertDialog.Builder(this)
                .setTitle(R.string.browser_find_in_page)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String query = input.getText().toString();
                    if (TextUtils.isEmpty(query))
                        return;
                    webView.setFindListener((activeMatchOrdinal, numberOfMatches, isDoneCounting) -> {
                        if (isDoneCounting && numberOfMatches == 0)
                            Toast.makeText(this, R.string.browser_find_no_results,
                                    Toast.LENGTH_SHORT).show();
                    });
                    webView.findAllAsync(query);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showWebViewInfo()
    {
        PackageInfo pkg = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                pkg = WebView.getCurrentWebViewPackage();
            } catch (Exception ignored) {
                /* Fall through to the package manager */
            }
        }
        if (pkg == null) {
            String[] packages = {
                    "com.google.android.webview",
                    "com.android.webview",
                    "com.google.android.webview.beta",
                    "com.google.android.webview.dev",
                    "com.google.android.webview.canary"
            };
            for (String name : packages) {
                try {
                    pkg = getPackageManager().getPackageInfo(name, 0);
                    break;
                } catch (Exception ignored) {
                    /* Try the next provider */
                }
            }
        }

        WebSettings settings = webView.getSettings();
        String yes = getString(R.string.yes);
        String no = getString(R.string.no);
        StringBuilder info = new StringBuilder();
        if (pkg != null) {
            info.append(getString(R.string.browser_webview_provider, pkg.packageName)).append('\n');
            info.append(getString(R.string.browser_webview_version,
                    pkg.versionName == null ? getString(R.string.browser_unknown) : pkg.versionName,
                    pkg.versionCode)).append("\n\n");
        } else {
            info.append(getString(R.string.browser_webview_provider,
                    getString(R.string.browser_unknown))).append("\n\n");
        }
        info.append(getString(R.string.browser_webview_user_agent, settings.getUserAgentString()))
                .append("\n\n");
        info.append(getString(R.string.browser_webview_javascript,
                settings.getJavaScriptEnabled() ? yes : no)).append('\n');
        info.append(getString(R.string.browser_webview_cookies,
                viewModel.pref.browserEnableCookies() ? yes : no)).append('\n');
        info.append(getString(R.string.browser_webview_storage,
                settings.getDomStorageEnabled() ? yes : no)).append('\n');
        info.append(getString(R.string.browser_webview_cache, settings.getCacheMode())).append('\n');
        info.append(getString(R.string.browser_webview_adblock,
                viewModel.pref.browserAdBlock() ? yes : no));

        new AlertDialog.Builder(this)
                .setTitle(R.string.browser_webview_info)
                .setMessage(info)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void exportCookies()
    {
        String url = viewModel.url.get();
        if (TextUtils.isEmpty(url))
            return;
        try {
            String json = BrowserCookieUtils.exportJson(url);
            if (json == null) {
                Snackbar.make(coordinatorLayout, R.string.browser_cookie_export_empty,
                        Snackbar.LENGTH_SHORT).show();
                return;
            }
            copyToClipboard(json);
            new AlertDialog.Builder(this)
                    .setTitle(R.string.browser_export_cookies)
                    .setMessage(json)
                    .setPositiveButton(R.string.copy, (dialog, which) -> {
                        copyToClipboard(json);
                        Toast.makeText(this, R.string.browser_cookie_export_done,
                                Toast.LENGTH_SHORT).show();
                    })
                    .setNeutralButton(R.string.share, (dialog, which) -> {
                        Intent share = new Intent(Intent.ACTION_SEND);
                        share.setType("text/plain");
                        share.putExtra(Intent.EXTRA_TEXT, json);
                        startActivity(Intent.createChooser(share, getString(R.string.share_via)));
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.browser_cookie_import_failed,
                    e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    private void importCookies()
    {
        int padding = (int)(getResources().getDisplayMetrics().density * 20);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(padding, padding / 2, padding, 0);

        EditText urlInput = new EditText(this);
        urlInput.setHint(R.string.browser_cookie_url_hint);
        urlInput.setSingleLine(true);
        String current = viewModel.url.get();
        if (!TextUtils.isEmpty(current))
            urlInput.setText(current);
        container.addView(urlInput);

        EditText cookieInput = new EditText(this);
        cookieInput.setHint(R.string.browser_cookie_json_hint);
        cookieInput.setMinLines(4);
        cookieInput.setGravity(Gravity.TOP | Gravity.START);
        container.addView(cookieInput);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.browser_import_cookies)
                .setView(container)
                .setPositiveButton(R.string.import_action, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener((v) -> {
                    String url = urlInput.getText().toString().trim();
                    String text = cookieInput.getText().toString().trim();
                    if (TextUtils.isEmpty(url) || TextUtils.isEmpty(text))
                        return;
                    if (!url.startsWith("http://") && !url.startsWith("https://"))
                        url = "https://" + url;
                    try {
                        int count = text.startsWith("{") || text.startsWith("[") ?
                                BrowserCookieUtils.importJson(text, url) :
                                BrowserCookieUtils.importCookies(url, text);
                        Toast.makeText(this, getString(R.string.browser_cookie_import_done, count),
                                Toast.LENGTH_SHORT).show();
                        dialog.dismiss();
                        webView.reload();
                    } catch (Exception e) {
                        Toast.makeText(this, getString(R.string.browser_cookie_import_failed,
                                e.getMessage()), Toast.LENGTH_LONG).show();
                    }
                }));
        dialog.show();
    }

    private void copyToClipboard(String text)
    {
        ClipboardManager manager = (ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
        if (manager != null)
            manager.setPrimaryClip(ClipData.newPlainText("cookies", text));
    }

    private void clearBrowsingData()
    {
        new AlertDialog.Builder(this)
                .setTitle(R.string.browser_clear_data)
                .setMessage(R.string.browser_clear_data_confirm)
                .setPositiveButton(R.string.clear, (dialog, which) -> doClearBrowsingData())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void doClearBrowsingData()
    {
        CookieManager.getInstance().removeAllCookies(null);
        CookieManager.getInstance().flush();
        WebStorage.getInstance().deleteAllData();
        WebViewDatabase.getInstance(this).clearHttpAuthUsernamePassword();
        WebViewDatabase.getInstance(this).clearUsernamePassword();
        WebViewDatabase.getInstance(this).clearFormData();
        webView.clearCache(true);
        webView.clearHistory();
        webView.clearFormData();
        Snackbar.make(coordinatorLayout, R.string.browser_clear_data_done,
                Snackbar.LENGTH_SHORT).show();
    }
    private void makeShareDialog(String url)
    {
        if (url == null)
            return;

        startActivity(Intent.createChooser(
                Utils.makeShareUrlIntent(url),
                getString(R.string.share_via)));
    }

    private void showCopyToClipboardDialog(String url)
    {
        if (url == null)
            return;

        Intent i = new Intent(this, SendTextToClipboard.class);
        i.putExtra(Intent.EXTRA_TEXT, url);
        startActivityForResult(i, 0);
    }

    private void showSettings()
    {
        Intent i = new Intent(this, SettingsActivity.class);
        i.putExtra(SettingsActivity.TAG_OPEN_PREFERENCE, SettingsActivity.BrowserSettings);
        settings.launch(i);
    }

    private void showBookmarks()
    {
        bookmarks.launch(new Intent(this, BrowserBookmarksActivity.class));
    }

    private void addBookmark()
    {
        disposables.add(viewModel.addBookmark()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe((bookmark) -> {
                            showBookmarkAddedSnackbar(bookmark);
                            isCurrentPageBookmarked = bookmark.url.equals(viewModel.url.get());
                        },
                        this::showAddBookmarkFailedSnackbar)
        );
    }

    private void showEditBookmarkDialog(BrowserBookmark bookmark)
    {
        if (bookmark == null)
            return;

        Intent i = new Intent(this, EditBookmarkActivity.class);
        i.putExtra(EditBookmarkActivity.TAG_BOOKMARK, bookmark);
        editBookmark.launch(i);
    }

    private void showBookmarkAddedSnackbar(BrowserBookmark bookmark)
    {
        Snackbar.make(coordinatorLayout,
                R.string.browser_bookmark_added,
                Snackbar.LENGTH_SHORT)
                .setAction(R.string.browser_bookmark_edit_menu,
                        (v) -> showEditBookmarkDialog(bookmark))
                .show();
    }

    private void showAddBookmarkFailedSnackbar(Throwable e)
    {
        Log.e(TAG, Log.getStackTraceString(e));

        Snackbar.make(coordinatorLayout,
                R.string.browser_bookmark_add_failed,
                Snackbar.LENGTH_SHORT)
                .show();
    }

    final ActivityResultLauncher<Intent> settings = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                /*
                 * Lazy applying settings
                 * TODO: consider other options for applying settings
                 */
                recreate();
            }
    );

    final ActivityResultLauncher<Intent> editBookmark = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                Intent data = result.getData();
                handleEditBookmarkRequest(result.getResultCode(), data);
            }
    );

    final ActivityResultLauncher<Intent> bookmarks = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                Intent data = result.getData();
                handleBookmarksRequest(data);
            }
    );

    private void handleEditBookmarkRequest(int resultCode, @Nullable Intent data)
    {
        if (resultCode != RESULT_OK || data == null)
            return;

        String action = data.getAction();
        if (action == null)
            return;

        BrowserBookmark bookmark = data.getParcelableExtra(EditBookmarkActivity.TAG_BOOKMARK);

        String message = null;
        switch (action) {
            case EditBookmarkActivity.TAG_RESULT_ACTION_DELETE_BOOKMARK:
                message = getResources().getQuantityString(R.plurals.browser_bookmark_deleted, 1);
                if (bookmark != null && bookmark.url.equals(viewModel.url.get()))
                    isCurrentPageBookmarked = false;
                break;
            case EditBookmarkActivity.TAG_RESULT_ACTION_DELETE_BOOKMARK_FAILED:
                message = getResources().getQuantityString(R.plurals.browser_bookmark_delete_failed, 1);
                break;
            case EditBookmarkActivity.TAG_RESULT_ACTION_APPLY_CHANGES_FAILED:
                message = getString(R.string.browser_bookmark_change_failed);
                break;
            case EditBookmarkActivity.TAG_RESULT_ACTION_APPLY_CHANGES:
                isCurrentPageBookmarked = bookmark != null &&
                        bookmark.url.equals(viewModel.url.get());
                break;
        }
        if (message != null)
            Snackbar.make(coordinatorLayout, message, Snackbar.LENGTH_SHORT).show();
    }

    private void handleBookmarksRequest(@Nullable Intent data)
    {
        String action = (data == null ? null : data.getAction());
        if (BrowserBookmarksActivity.TAG_ACTION_OPEN_BOOKMARK.equals(action)) {
            BrowserBookmark bookmark = data.getParcelableExtra(BrowserBookmarksActivity.TAG_BOOKMARK);
            if (bookmark == null)
                return;
            viewModel.url.set(bookmark.url);
            viewModel.loadUrl(webView);
        } else {
            checkIsCurrentPageBookmarked();
        }
    }

    @Override
    public void onBackPressed()
    {
        if (webView.canGoBack()) {
            doubleBackPressed = false;
            webView.goBack();
        } else {
            if (doubleBackPressed) {
                doubleBackPressed = false;
                super.onBackPressed();
            } else {
                doubleBackPressed = true;
                Toast.makeText(this,
                        R.string.browser_back_pressed,
                        Toast.LENGTH_SHORT)
                        .show();
            }
        }
    }
}
