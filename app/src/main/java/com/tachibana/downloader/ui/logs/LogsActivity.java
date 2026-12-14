/*
 * Copyright (C) 2024 Download Navi contributors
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

package com.tachibana.downloader.ui.logs;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import com.tachibana.downloader.R;
import com.tachibana.downloader.core.log.AppLog;
import com.tachibana.downloader.core.utils.Utils;

public class LogsActivity extends AppCompatActivity
{
    private static final long REFRESH_INTERVAL = 1000;

    private TextView logText;
    private ScrollView logScroll;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private int lastVersion = -1;

    private final Runnable refresh = new Runnable() {
        @Override
        public void run()
        {
            refreshNow();
            handler.postDelayed(this, REFRESH_INTERVAL);
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState)
    {
        setTheme(Utils.getAppTheme(getApplicationContext()));
        super.onCreate(savedInstanceState);

        setContentView(R.layout.activity_logs);

        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(true);
            actionBar.setTitle(R.string.logs_title);
        }

        logText = findViewById(R.id.log_text);
        logScroll = findViewById(R.id.log_scroll);

        AppLog.init(getApplicationContext());
        refreshNow();
        handler.postDelayed(refresh, REFRESH_INTERVAL);
    }

    @Override
    protected void onDestroy()
    {
        handler.removeCallbacks(refresh);
        super.onDestroy();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu)
    {
        getMenuInflater().inflate(R.menu.logs, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item)
    {
        int itemId = item.getItemId();
        if (itemId == android.R.id.home) {
            finish();
            return true;
        } else if (itemId == R.id.action_share) {
            shareLogs();
            return true;
        } else if (itemId == R.id.action_clear) {
            AppLog.clear();
            lastVersion = -1;
            refreshNow();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void refreshNow()
    {
        int version = AppLog.getVersion();
        if (version == lastVersion)
            return;
        lastVersion = version;

        boolean atBottom = isAtBottom();
        String text = AppLog.asText();
        logText.setText(text.isEmpty() ? getString(R.string.logs_empty) : text);
        if (atBottom) {
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private boolean isAtBottom()
    {
        View child = logScroll.getChildAt(0);
        if (child == null)
            return true;
        return child.getBottom() - (logScroll.getHeight() + logScroll.getScrollY()) < 80;
    }

    private void shareLogs()
    {
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_SUBJECT, getString(R.string.logs_title));
        intent.putExtra(Intent.EXTRA_TEXT, AppLog.asText());
        startActivity(Intent.createChooser(intent, getString(R.string.logs_share)));
    }
}
