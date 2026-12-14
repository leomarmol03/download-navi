/*
 * Copyright (C) 2019-2022 Tachibana General Laboratories, LLC
 * Copyright (C) 2019-2022 Yaroslav Pronin <proninyaroslav@mail.ru>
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

package com.tachibana.downloader.ui.settings.sections;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.TextUtils;
import android.widget.EditText;
import android.widget.Toast;

import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.ViewModelProvider;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SeekBarPreference;
import androidx.preference.SwitchPreferenceCompat;

import com.tachibana.downloader.R;
import com.tachibana.downloader.core.InputFilterMinMax;
import com.tachibana.downloader.core.RepositoryHelper;
import com.tachibana.downloader.core.aria2.Aria2Binary;
import com.tachibana.downloader.core.aria2.Aria2Daemon;
import com.tachibana.downloader.core.settings.SettingsRepository;
import com.tachibana.downloader.core.utils.Utils;
import com.tachibana.downloader.ui.BaseAlertDialog;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

import io.reactivex.disposables.CompositeDisposable;
import io.reactivex.disposables.Disposable;

public class BehaviorSettingsFragment extends PreferenceFragmentCompat
        implements Preference.OnPreferenceChangeListener
{
    @SuppressWarnings("unused")
    private static final String TAG = BehaviorSettingsFragment.class.getSimpleName();

    private static final String TAG_CUSTOM_BATTERY_DIALOG = "custom_battery_dialog";

    private SettingsRepository pref;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private BaseAlertDialog.SharedViewModel dialogViewModel;

    public static BehaviorSettingsFragment newInstance()
    {
        BehaviorSettingsFragment fragment = new BehaviorSettingsFragment();
        fragment.setArguments(new Bundle());

        return fragment;
    }

    @Override
    public void onCreate(Bundle savedInstanceState)
    {
        super.onCreate(savedInstanceState);

        dialogViewModel = new ViewModelProvider(getActivity()).get(BaseAlertDialog.SharedViewModel.class);

        pref = RepositoryHelper.getSettingsRepository(getActivity().getApplicationContext());

        String keyAutostart = getString(R.string.pref_key_autostart);
        SwitchPreferenceCompat autostart = findPreference(keyAutostart);
        if (autostart != null) {
            autostart.setChecked(pref.autostart());
            bindOnPreferenceChangeListener(autostart);
        }

        String keyCpuSleep = getString(R.string.pref_key_cpu_do_not_sleep);
        SwitchPreferenceCompat cpuSleep = findPreference(keyCpuSleep);
        if (cpuSleep != null) {
            cpuSleep.setChecked(pref.cpuDoNotSleep());
            bindOnPreferenceChangeListener(cpuSleep);
        }

        String keyOnlyCharging = getString(R.string.pref_key_download_only_when_charging);
        SwitchPreferenceCompat onlyCharging = findPreference(keyOnlyCharging);
        if (onlyCharging != null) {
            onlyCharging.setChecked(pref.onlyCharging());
            bindOnPreferenceChangeListener(onlyCharging);
        }

        String keyBatteryControl = getString(R.string.pref_key_battery_control);
        SwitchPreferenceCompat batteryControl = findPreference(keyBatteryControl);
        if (batteryControl != null) {
            batteryControl.setSummary(getString(R.string.pref_battery_control_summary,
                    Utils.getDefaultBatteryLowLevel()));
            batteryControl.setChecked(pref.batteryControl());
            bindOnPreferenceChangeListener(batteryControl);
        }

        String keyCustomBatteryControl = getString(R.string.pref_key_custom_battery_control);
        SwitchPreferenceCompat customBatteryControl = findPreference(keyCustomBatteryControl);
        if (customBatteryControl != null) {
            customBatteryControl.setSummary(getString(R.string.pref_custom_battery_control_summary,
                    Utils.getDefaultBatteryLowLevel()));
            customBatteryControl.setChecked(pref.customBatteryControl());
            bindOnPreferenceChangeListener(customBatteryControl);
        }

        String keyCustomBatteryControlValue = getString(R.string.pref_key_custom_battery_control_value);
        SeekBarPreference customBatteryControlValue = findPreference(keyCustomBatteryControlValue);
        if (customBatteryControlValue != null) {
            customBatteryControlValue.setValue(pref.customBatteryControlValue());
            customBatteryControlValue.setMin(10);
            customBatteryControlValue.setMax(90);
            bindOnPreferenceChangeListener(customBatteryControlValue);
        }

        String keyUnmeteredOnly = getString(R.string.pref_key_umnetered_connections_only);
        SwitchPreferenceCompat unmeteredOnly = findPreference(keyUnmeteredOnly);
        if (unmeteredOnly != null) {
            unmeteredOnly.setChecked(pref.unmeteredConnectionsOnly());
            bindOnPreferenceChangeListener(unmeteredOnly);
        }

        String keyRoaming = getString(R.string.pref_key_enable_roaming);
        SwitchPreferenceCompat roaming = findPreference(keyRoaming);
        if (roaming != null) {
            roaming.setChecked(pref.enableRoaming());
            bindOnPreferenceChangeListener(roaming);
        }

        String keyReplaceDuplicateDownloads = getString(R.string.pref_key_replace_duplicate_downloads);
        SwitchPreferenceCompat replaceDuplicateDownloads = findPreference(keyReplaceDuplicateDownloads);
        if (replaceDuplicateDownloads != null) {
            replaceDuplicateDownloads.setChecked(pref.replaceDuplicateDownloads());
            bindOnPreferenceChangeListener(replaceDuplicateDownloads);
        }

        String keyAutoConnect = getString(R.string.pref_key_auto_connect);
        SwitchPreferenceCompat autoConnect = findPreference(keyAutoConnect);
        if (autoConnect != null) {
            autoConnect.setChecked(pref.autoConnect());
            bindOnPreferenceChangeListener(autoConnect);
        }

        String keyTimeout = getString(R.string.pref_key_timeout);
        EditTextPreference timeout = findPreference(keyTimeout);
        if (timeout != null) {
            timeout.setDialogMessage(R.string.pref_timeout_summary);
            String value = Integer.toString(pref.timeout());
            timeout.setOnBindEditTextListener((editText) ->
                    editText.setFilters(new InputFilter[]{new InputFilterMinMax(0, Integer.MAX_VALUE)}));
            timeout.setSummary(value);
            timeout.setText(value);
            bindOnPreferenceChangeListener(timeout);
        }

        initAria2Settings();
    }

    private void initAria2Settings()
    {
        ListPreference engine = findPreference(getString(R.string.pref_key_download_engine));
        if (engine != null) {
            engine.setValue(String.valueOf(pref.downloadEngine()));
            bindOnPreferenceChangeListener(engine);
        }

        EditTextPreference split = findPreference(getString(R.string.pref_key_aria2_split));
        if (split != null) {
            String value = String.valueOf(pref.aria2Split());
            split.setText(value);
            split.setSummary(value);
            split.setOnBindEditTextListener((editText) ->
                    editText.setFilters(new InputFilter[]{new InputFilterMinMax(1, 16)}));
            bindOnPreferenceChangeListener(split);
        }

        EditTextPreference maxConn = findPreference(
                getString(R.string.pref_key_aria2_max_connection_per_server));
        if (maxConn != null) {
            String value = String.valueOf(pref.aria2MaxConnectionPerServer());
            maxConn.setText(value);
            maxConn.setSummary(value);
            maxConn.setOnBindEditTextListener((editText) ->
                    editText.setFilters(new InputFilter[]{new InputFilterMinMax(1, 16)}));
            bindOnPreferenceChangeListener(maxConn);
        }

        EditTextPreference minSplit = findPreference(
                getString(R.string.pref_key_aria2_min_split_size));
        if (minSplit != null) {
            minSplit.setText(pref.aria2MinSplitSize());
            minSplit.setSummary(pref.aria2MinSplitSize());
            bindOnPreferenceChangeListener(minSplit);
        }

        ListPreference allocation = findPreference(
                getString(R.string.pref_key_aria2_file_allocation));
        if (allocation != null) {
            allocation.setValue(pref.aria2FileAllocation());
            bindOnPreferenceChangeListener(allocation);
        }

        SwitchPreferenceCompat continueDownload = findPreference(
                getString(R.string.pref_key_aria2_continue));
        if (continueDownload != null) {
            continueDownload.setChecked(pref.aria2Continue());
            bindOnPreferenceChangeListener(continueDownload);
        }

        SwitchPreferenceCompat checkIntegrity = findPreference(
                getString(R.string.pref_key_aria2_check_integrity));
        if (checkIntegrity != null) {
            checkIntegrity.setChecked(pref.aria2CheckIntegrity());
            bindOnPreferenceChangeListener(checkIntegrity);
        }

        EditTextPreference custom = findPreference(
                getString(R.string.pref_key_aria2_custom_options));
        if (custom != null) {
            custom.setText(pref.aria2CustomOptions());
            custom.setSummary(pref.aria2CustomOptions());
            bindOnPreferenceChangeListener(custom);
        }

        updateAria2BinarySummary();

        Preference update = findPreference(getString(R.string.pref_key_aria2_update_binary));
        if (update != null)
            update.setOnPreferenceClickListener((p) -> {
                showAria2UpdateDialog();
                return true;
            });

        Preference reset = findPreference(getString(R.string.pref_key_aria2_reset_binary));
        if (reset != null)
            reset.setOnPreferenceClickListener((p) -> {
                Context ctx = getActivity().getApplicationContext();
                new Thread(() -> {
                    Aria2Binary.removeUpdate(ctx);
                    Aria2Daemon.getInstance(ctx).restart();
                }, "aria2-reset").start();
                Toast.makeText(ctx, R.string.pref_aria2_reset_done, Toast.LENGTH_SHORT).show();
                updateAria2BinarySummary();
                return true;
            });
    }

    private void updateAria2BinarySummary()
    {
        Preference info = findPreference("aria2_binary_info");
        if (info == null || getActivity() == null)
            return;

        Context ctx = getActivity().getApplicationContext();
        if (!Aria2Binary.isAvailableQuick(ctx)) {
            info.setSummary(R.string.pref_aria2_not_available);
            return;
        }
        info.setSummary(getString(R.string.pref_aria2_binary_summary,
                getString(R.string.pref_aria2_version_unknown)));

        new Thread(() -> {
            String version = Aria2Binary.version(ctx);
            if (getActivity() == null)
                return;
            getActivity().runOnUiThread(() -> {
                if (version == null)
                    info.setSummary(R.string.pref_aria2_not_available);
                else
                    info.setSummary(getString(R.string.pref_aria2_binary_summary, version));
            });
        }, "aria2-version").start();
    }

    private void showAria2UpdateDialog()
    {
        if (getActivity() == null)
            return;

        EditText input = new EditText(getActivity());
        input.setHint(R.string.pref_aria2_update_url_hint);

        new AlertDialog.Builder(getActivity())
                .setTitle(R.string.pref_aria2_update_title)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    String url = input.getText().toString().trim();
                    if (!url.isEmpty())
                        downloadAria2Binary(url);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void downloadAria2Binary(String url)
    {
        if (getActivity() == null)
            return;
        final Context ctx = getActivity().getApplicationContext();

        new Thread(() -> {
            boolean installed = false;
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(120000);
                conn.setInstanceFollowRedirects(true);
                conn.connect();
                try (InputStream in = conn.getInputStream()) {
                    installed = Aria2Binary.installUpdate(ctx, in);
                }
            } catch (Exception e) {
                installed = false;
            }

            final boolean ok = installed;
            if (ok)
                Aria2Daemon.getInstance(ctx).restart();
            if (getActivity() == null)
                return;
            getActivity().runOnUiThread(() -> {
                Toast.makeText(ctx,
                        ok ? R.string.pref_aria2_update_done : R.string.pref_aria2_update_failed,
                        Toast.LENGTH_LONG).show();
                if (ok)
                    updateAria2BinarySummary();
            });
        }, "aria2-update").start();
    }

    @Override
    public void onStop()
    {
        super.onStop();

        disposables.clear();
    }

    @Override
    public void onStart()
    {
        super.onStart();

        subscribeAlertDialog();
    }

    private void subscribeAlertDialog()
    {
        Disposable d = dialogViewModel.observeEvents()
                .subscribe((event) -> {
                    if (event.dialogTag == null || !event.dialogTag.equals(TAG_CUSTOM_BATTERY_DIALOG))
                        return;
                    if (event.type == BaseAlertDialog.EventType.NEGATIVE_BUTTON_CLICKED)
                        disableCustomBatteryControl();
                });
        disposables.add(d);
    }

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey)
    {
        setPreferencesFromResource(R.xml.pref_behavior, rootKey);
    }

    private void bindOnPreferenceChangeListener(Preference preference)
    {
        preference.setOnPreferenceChangeListener(this);
    }

    @Override
    public boolean onPreferenceChange(final Preference preference, Object newValue)
    {
        if (preference.getKey().equals(getString(R.string.pref_key_autostart))) {
            pref.autostart((boolean)newValue);
            Utils.enableBootReceiver(getActivity(), (boolean)newValue);

        } else if(preference.getKey().equals(getString(R.string.pref_key_cpu_do_not_sleep))) {
            pref.cpuDoNotSleep((boolean)newValue);

        } else if(preference.getKey().equals(getString(R.string.pref_key_download_only_when_charging))) {
            pref.onlyCharging((boolean)newValue);
            if(!((SwitchPreferenceCompat) preference).isChecked())
                disableBatteryControl();

        } else if(preference.getKey().equals(getString(R.string.pref_key_battery_control))) {
            pref.batteryControl((boolean)newValue);
            if(((SwitchPreferenceCompat) preference).isChecked())
                disableCustomBatteryControl();

        } else if(preference.getKey().equals(getString(R.string.pref_key_custom_battery_control))) {
            pref.customBatteryControl((boolean)newValue);
            if (!((SwitchPreferenceCompat) preference).isChecked())
                showCustomBatteryDialog();

        } else if(preference.getKey().equals(getString(R.string.pref_key_custom_battery_control_value))) {
            pref.customBatteryControlValue((int)newValue);

        } else if(preference.getKey().equals(getString(R.string.pref_key_umnetered_connections_only))) {
            pref.unmeteredConnectionsOnly((boolean)newValue);

        } else if(preference.getKey().equals(getString(R.string.pref_key_enable_roaming))) {
            pref.enableRoaming((boolean)newValue);

        } else if(preference.getKey().equals(getString(R.string.pref_key_replace_duplicate_downloads))) {
            pref.replaceDuplicateDownloads((boolean)newValue);

        } else if(preference.getKey().equals(getString(R.string.pref_key_auto_connect))) {
            pref.autoConnect((boolean)newValue);

        } else if(preference.getKey().equals(getString(R.string.pref_key_timeout))) {
            int value = 0;
            if (!TextUtils.isEmpty((String)newValue))
                value = Integer.parseInt((String)newValue);
            pref.timeout(value);
            preference.setSummary(Integer.toString(value));

        } else if(preference.getKey().equals(getString(R.string.pref_key_download_engine))) {
            try {
                pref.downloadEngine(Integer.parseInt((String)newValue));
            } catch (NumberFormatException e) {
                pref.downloadEngine(0);
            }

        } else if(preference.getKey().equals(getString(R.string.pref_key_aria2_split))) {
            int value = 16;
            try {
                value = Integer.parseInt((String)newValue);
            } catch (NumberFormatException e) { /* Keep default */ }
            pref.aria2Split(value);
            preference.setSummary(Integer.toString(value));

        } else if(preference.getKey().equals(getString(R.string.pref_key_aria2_max_connection_per_server))) {
            int value = 16;
            try {
                value = Integer.parseInt((String)newValue);
            } catch (NumberFormatException e) { /* Keep default */ }
            pref.aria2MaxConnectionPerServer(value);
            preference.setSummary(Integer.toString(value));

        } else if(preference.getKey().equals(getString(R.string.pref_key_aria2_min_split_size))) {
            String value = TextUtils.isEmpty((String)newValue) ? "1M" : (String)newValue;
            pref.aria2MinSplitSize(value);
            preference.setSummary(value);

        } else if(preference.getKey().equals(getString(R.string.pref_key_aria2_file_allocation))) {
            pref.aria2FileAllocation((String)newValue);

        } else if(preference.getKey().equals(getString(R.string.pref_key_aria2_continue))) {
            pref.aria2Continue((boolean)newValue);

        } else if(preference.getKey().equals(getString(R.string.pref_key_aria2_check_integrity))) {
            pref.aria2CheckIntegrity((boolean)newValue);

        } else if(preference.getKey().equals(getString(R.string.pref_key_aria2_custom_options))) {
            pref.aria2CustomOptions((String)newValue);
            preference.setSummary((String)newValue);
        }

        return true;
    }

    private void showCustomBatteryDialog()
    {
        FragmentManager fm = getChildFragmentManager();
        if (fm.findFragmentByTag(TAG_CUSTOM_BATTERY_DIALOG) == null) {
            BaseAlertDialog customBatteryDialog = BaseAlertDialog.newInstance(
                    getString(R.string.warning),
                    getString(R.string.pref_custom_battery_control_dialog_summary),
                    0,
                    getString(R.string.yes),
                    getString(R.string.no),
                    null,
                    true);

            customBatteryDialog.show(fm, TAG_CUSTOM_BATTERY_DIALOG);
        }
    }

    private void disableBatteryControl()
    {
        String keyBatteryControl = getString(R.string.pref_key_battery_control);
        SwitchPreferenceCompat batteryControl = findPreference(keyBatteryControl);
        if (batteryControl != null)
            batteryControl.setChecked(false);
        pref.batteryControl(false);
        disableCustomBatteryControl();
    }

    private void disableCustomBatteryControl()
    {
        String keyCustomBatteryControl = getString(R.string.pref_key_custom_battery_control);
        SwitchPreferenceCompat batteryControl = findPreference(keyCustomBatteryControl);
        if (batteryControl != null)
            batteryControl.setChecked(false);
        pref.customBatteryControl(false);
    }
}
