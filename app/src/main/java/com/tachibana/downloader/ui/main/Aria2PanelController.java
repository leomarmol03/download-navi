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

package com.tachibana.downloader.ui.main;

import android.content.Intent;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.ImageButton;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.textfield.TextInputEditText;
import com.tachibana.downloader.R;
import com.tachibana.downloader.core.RepositoryHelper;
import com.tachibana.downloader.core.aria2.Aria2Binary;
import com.tachibana.downloader.core.aria2.Aria2Client;
import com.tachibana.downloader.core.aria2.Aria2Daemon;
import com.tachibana.downloader.core.model.DownloadEngine;
import com.tachibana.downloader.core.settings.SettingsRepository;
import com.tachibana.downloader.ui.logs.LogsActivity;
import com.tachibana.downloader.ui.settings.SettingsActivity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/*
 * Controls the right-hand aria2 drawer: live stats, quick options and actions.
 */
final class Aria2PanelController
{
    private static final long POLL_INTERVAL = 1000;

    private final AppCompatActivity activity;
    private final SettingsRepository pref;
    private final Aria2Daemon daemon;
    private final DownloadEngine engine;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final AtomicBoolean refreshInFlight = new AtomicBoolean(false);

    private View root;
    private View scrim;
    private View edgeHandle;
    private View header;
    private View panel;
    private TextView statusDot;
    private TextView statusText;
    private TextView versionText;
    private TextView speedText;
    private TextView countsText;
    private TextView connectionsText;
    private TextInputEditText maxActive;
    private TextInputEditText speedLimit;
    private TextInputEditText split;
    private TextInputEditText maxConnections;
    private TextInputEditText minSplit;
    private Spinner fileAllocation;
    private CheckBox continueDownload;
    private CheckBox checkIntegrity;
    private TextInputEditText customOptions;

    private boolean open;
    private boolean polling;
    private float swipeDownX;
    private float swipeDownY;
    private boolean swipeTracking;
    private boolean swipeTriggered;
    private int touchSlop;
    private float swipeThreshold;

    Aria2PanelController(@NonNull AppCompatActivity activity)
    {
        this.activity = activity;
        this.touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        this.swipeThreshold = activity.getResources().getDisplayMetrics().density * 56f;
        this.pref = RepositoryHelper.getSettingsRepository(activity.getApplicationContext());
        this.daemon = Aria2Daemon.getInstance(activity.getApplicationContext());
        this.engine = DownloadEngine.getInstance(activity.getApplicationContext());
    }

    void bind()
    {
        root = activity.findViewById(R.id.aria2_panel_root);
        if (root == null)
            return;

        scrim = root.findViewById(R.id.aria2_panel_scrim);
        panel = root.findViewById(R.id.aria2_panel);
        edgeHandle = activity.findViewById(R.id.aria2_edge_handle);
        header = root.findViewById(R.id.aria2_panel_header);
        statusDot = root.findViewById(R.id.aria2_panel_status_dot);
        statusText = root.findViewById(R.id.aria2_panel_status);
        versionText = root.findViewById(R.id.aria2_panel_version);
        speedText = root.findViewById(R.id.aria2_panel_speed);
        countsText = root.findViewById(R.id.aria2_panel_counts);
        connectionsText = root.findViewById(R.id.aria2_panel_connections);
        maxActive = root.findViewById(R.id.aria2_panel_max_active);
        speedLimit = root.findViewById(R.id.aria2_panel_speed_limit);
        split = root.findViewById(R.id.aria2_panel_split);
        maxConnections = root.findViewById(R.id.aria2_panel_max_connections);
        minSplit = root.findViewById(R.id.aria2_panel_min_split);
        fileAllocation = root.findViewById(R.id.aria2_panel_file_allocation);
        continueDownload = root.findViewById(R.id.aria2_panel_continue);
        checkIntegrity = root.findViewById(R.id.aria2_panel_check_integrity);
        customOptions = root.findViewById(R.id.aria2_panel_custom_options);

        String[] allocations = activity.getResources()
                .getStringArray(R.array.aria2_file_allocation_values);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity,
                android.R.layout.simple_spinner_item, allocations);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        fileAllocation.setAdapter(adapter);

        ImageButton close = root.findViewById(R.id.aria2_panel_close);
        close.setOnClickListener((v) -> close());
        scrim.setOnClickListener((v) -> close());
        root.findViewById(R.id.aria2_panel_apply).setOnClickListener((v) -> apply());
        root.findViewById(R.id.aria2_panel_pause_all).setOnClickListener((v) -> {
            engine.pauseAllDownloads();
            scheduleRefresh(250);
        });
        root.findViewById(R.id.aria2_panel_resume_all).setOnClickListener((v) -> {
            engine.resumeDownloads(false);
            scheduleRefresh(250);
        });
        root.findViewById(R.id.aria2_panel_restart).setOnClickListener((v) -> confirmRestart());
        root.findViewById(R.id.aria2_panel_logs).setOnClickListener((v) -> {
            close();
            activity.startActivity(new Intent(activity, LogsActivity.class));
        });
        root.findViewById(R.id.aria2_panel_settings).setOnClickListener((v) -> {
            close();
            activity.startActivity(new Intent(activity, SettingsActivity.class));
        });

        if (edgeHandle != null)
            edgeHandle.setOnTouchListener((v, e) -> handleSwipe(e, true));
        if (header != null)
            header.setOnTouchListener((v, e) -> handleSwipe(e, false));
    }

    private boolean handleSwipe(MotionEvent event, boolean opening)
    {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                swipeDownX = event.getX();
                swipeDownY = event.getY();
                swipeTracking = true;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!swipeTracking)
                    return false;
                if (Math.abs(event.getX() - swipeDownX) > touchSlop &&
                        Math.abs(event.getX() - swipeDownX) > Math.abs(event.getY() - swipeDownY)) {
                    swipeTriggered = true;
                    return true;
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                boolean triggered = swipeTracking && (swipeTriggered ||
                        Math.abs(event.getX() - swipeDownX) > swipeThreshold);
                swipeTracking = false;
                swipeTriggered = false;
                if (!triggered)
                    return true;
                if (opening && event.getX() - swipeDownX < 0)
                    open();
                else if (!opening && event.getX() - swipeDownX > 0)
                    close();
                return true;
            default:
                return false;
        }
    }

    boolean isOpen()
    {
        return open;
    }

    void open()
    {
        if (root == null || open)
            return;

        open = true;
        loadPrefs();
        root.setVisibility(View.VISIBLE);
        panel.setTranslationX(activity.getResources().getDimensionPixelSize(R.dimen.aria2_panel_width));
        panel.animate().translationX(0).setDuration(220).start();
        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(220).start();
        startPolling();
    }

    void close()
    {
        if (root == null || !open)
            return;

        open = false;
        stopPolling();
        panel.animate().translationX(
                activity.getResources().getDimensionPixelSize(R.dimen.aria2_panel_width))
                .setDuration(180)
                .withEndAction(() -> root.setVisibility(View.GONE))
                .start();
        scrim.animate().alpha(0f).setDuration(180).start();
    }

    void onStart()
    {
        if (open)
            startPolling();
    }

    void onStop()
    {
        stopPolling();
    }

    private void startPolling()
    {
        if (polling)
            return;
        polling = true;
        scheduleRefresh(0);
    }

    private void stopPolling()
    {
        polling = false;
        handler.removeCallbacksAndMessages(null);
    }

    private void scheduleRefresh(long delay)
    {
        if (!polling)
            return;
        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(this::refresh, delay);
    }

    private void refresh()
    {
        if (!polling)
            return;
        if (!refreshInFlight.compareAndSet(false, true))
            return;

        final boolean available = Aria2Binary.isAvailableQuick(activity);
        if (!available) {
            refreshInFlight.set(false);
            renderUnavailable();
            scheduleRefresh(POLL_INTERVAL);
            return;
        }

        new Thread(() -> {
            String version = null;
            long downloadSpeed = 0;
            long uploadSpeed = 0;
            int active = 0;
            int waiting = 0;
            int stopped = 0;
            int connections = 0;
            boolean connected = false;
            try {
                Aria2Client client = daemon.getClient();
                JSONObject stat = client.getGlobalStat();
                downloadSpeed = stat.optLong("downloadSpeed");
                uploadSpeed = stat.optLong("uploadSpeed");
                active = stat.optInt("numActive");
                waiting = stat.optInt("numWaiting");
                stopped = stat.optInt("numStopped");
                version = client.getVersion().optString("version");
                JSONArray activeList = client.tellActive();
                for (int i = 0; i < activeList.length(); i++) {
                    JSONObject item = activeList.optJSONObject(i);
                    if (item != null)
                        connections += item.optInt("connections");
                }
                connected = true;
            } catch (Exception e) {
                /* The next poll retries; the UI stays on the last known state. */
            }

            final boolean isConnected = connected;
            final String ver = version;
            final long dl = downloadSpeed;
            final long ul = uploadSpeed;
            final int a = active;
            final int w = waiting;
            final int s = stopped;
            final int c = connections;
            activity.runOnUiThread(() -> {
                render(isConnected, ver, dl, ul, a, w, s, c);
                refreshInFlight.set(false);
                scheduleRefresh(POLL_INTERVAL);
            });
        }, "aria2-panel-stats").start();
    }

    private void render(boolean connected, String version, long downloadSpeed,
                        long uploadSpeed, int active, int waiting, int stopped, int connections)
    {
        if (statusDot == null)
            return;

        statusDot.setTextColor(connected ? Color.parseColor("#4CAF50") : Color.parseColor("#F44336"));
        statusText.setText(connected ?
                R.string.aria2_panel_status_connected : R.string.aria2_panel_status_disconnected);
        versionText.setText(version == null ? "" :
                activity.getString(R.string.aria2_panel_version, version));
        speedText.setText(activity.getString(R.string.aria2_panel_speed,
                formatSpeed(downloadSpeed), formatSpeed(uploadSpeed)));
        countsText.setText(activity.getString(R.string.aria2_panel_counts, active, waiting, stopped));
        connectionsText.setText(activity.getString(R.string.aria2_panel_connections, connections));
    }

    private void renderUnavailable()
    {
        if (statusDot == null)
            return;
        statusDot.setTextColor(Color.parseColor("#F44336"));
        statusText.setText(R.string.aria2_panel_no_binary);
        versionText.setText("");
        speedText.setText("");
        countsText.setText("");
        connectionsText.setText("");
    }

    private String formatSpeed(long bytesPerSecond)
    {
        return Formatter.formatFileSize(activity, bytesPerSecond);
    }

    private void loadPrefs()
    {
        maxActive.setText(String.valueOf(pref.maxActiveDownloads()));
        speedLimit.setText(String.valueOf(pref.speedLimit()));
        split.setText(String.valueOf(pref.aria2Split()));
        maxConnections.setText(String.valueOf(pref.aria2MaxConnectionPerServer()));
        minSplit.setText(pref.aria2MinSplitSize());
        continueDownload.setChecked(pref.aria2Continue());
        checkIntegrity.setChecked(pref.aria2CheckIntegrity());
        customOptions.setText(pref.aria2CustomOptions());

        String[] allocations = activity.getResources()
                .getStringArray(R.array.aria2_file_allocation_values);
        String current = pref.aria2FileAllocation();
        for (int i = 0; i < allocations.length; i++) {
            if (allocations[i].equals(current)) {
                fileAllocation.setSelection(i);
                break;
            }
        }
    }

    private void apply()
    {
        Integer max = parseNumber(maxActive, 1, 64);
        Integer limit = parseNumber(speedLimit, 0, Integer.MAX_VALUE);
        Integer splitValue = parseNumber(split, 1, 16);
        Integer maxConn = parseNumber(maxConnections, 1, 16);
        String minSplitValue = minSplit.getText() == null ? "" :
                minSplit.getText().toString().trim().toUpperCase(Locale.US);

        if (max == null || limit == null || splitValue == null || maxConn == null ||
                !isValidMinSplit(minSplitValue)) {
            Toast.makeText(activity, R.string.aria2_panel_invalid, Toast.LENGTH_SHORT).show();
            return;
        }

        pref.maxActiveDownloads(max);
        pref.speedLimit(limit);
        pref.aria2Split(splitValue);
        pref.aria2MaxConnectionPerServer(maxConn);
        pref.aria2MinSplitSize(minSplitValue);
        pref.aria2FileAllocation((String)fileAllocation.getSelectedItem());
        pref.aria2Continue(continueDownload.isChecked());
        pref.aria2CheckIntegrity(checkIntegrity.isChecked());
        pref.aria2CustomOptions(customOptions.getText() == null ? "" :
                customOptions.getText().toString());

        new Thread(() -> {
            daemon.applyGlobalOptions(pref);
            activity.runOnUiThread(() -> {
                Toast.makeText(activity, R.string.aria2_panel_saved, Toast.LENGTH_SHORT).show();
                scheduleRefresh(250);
            });
        }, "aria2-panel-apply").start();
    }

    private boolean isValidMinSplit(String value)
    {
        if (!value.matches("\\d+[KMG]"))
            return false;
        long bytes;
        try {
            long n = Long.parseLong(value.substring(0, value.length() - 1));
            char unit = value.charAt(value.length() - 1);
            bytes = n * (unit == 'K' ? 1024L : unit == 'M' ? 1024L * 1024L : 1024L * 1024L * 1024L);
        } catch (NumberFormatException e) {
            return false;
        }
        return bytes >= 1024L * 1024L && bytes <= 1024L * 1024L * 1024L;
    }

    private Integer parseNumber(TextInputEditText field, int min, int max)
    {
        if (field.getText() == null)
            return null;
        try {
            int value = Integer.parseInt(field.getText().toString().trim());
            return (value < min || value > max) ? null : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void confirmRestart()
    {
        new AlertDialog.Builder(activity)
                .setMessage(R.string.aria2_panel_restart_confirm)
                .setPositiveButton(R.string.ok, (dialog, which) -> {
                    new Thread(() -> {
                        daemon.restart();
                        activity.runOnUiThread(() -> {
                            Toast.makeText(activity, R.string.aria2_panel_restart_done,
                                    Toast.LENGTH_SHORT).show();
                            scheduleRefresh(250);
                        });
                    }, "aria2-panel-restart").start();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }
}
