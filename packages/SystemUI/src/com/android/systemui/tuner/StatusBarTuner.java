/*
 * Copyright (C) 2017 The LineageOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.systemui.tuner;

import android.content.Context;
import android.os.Bundle;
import android.os.Vibrator;
import android.os.UserHandle;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.text.InputFilter;
import android.text.InputType;

import androidx.annotation.Nullable;
import androidx.preference.EditTextPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceScreen;
import androidx.preference.SeekBarPreference;

import com.android.internal.logging.MetricsLogger;
import com.android.internal.logging.nano.MetricsProto.MetricsEvent;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;
import com.android.systemui.Dependency;
import com.android.systemui.res.R;
import com.android.systemui.statusbar.pipeline.ims.ui.viewmodel.BaseImsStatusBarIconViewModel;
import com.android.systemui.statusbar.pipeline.mobile.domain.interactor.NetworkTypeLabels;

public class StatusBarTuner extends SettingsBasePreferenceFragment {

    private static final String HORIZONTAL_OFFSET = "system:status_bar_network_type_horizontal_offset";
    private static final String VERTICAL_OFFSET = "system:status_bar_network_type_vertical_offset";

    private MetricsLogger mMetricsLogger;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.status_bar_prefs, rootKey);
        if (!isVoiceCapable(requireContext())) {
            removeMobilePreferences();
        } else {
            setupNetworkOffset(HORIZONTAL_OFFSET);
            setupNetworkOffset(VERTICAL_OFFSET);
            setupNetworkLabel(NetworkTypeLabels.FOUR_G);
            setupNetworkLabel(NetworkTypeLabels.FIVE_G);
        }
        if (!hasVibrator(requireContext())) {
            Preference pref = findPreference("volume");
            if (pref != null) {
                getPreferenceScreen().removePreference(pref);
            }
        }
    }

    private void setupNetworkOffset(String key) {
        SeekBarPreference pref = findPreference(key);
        if (pref == null) return;
        TunerService tuner = Dependency.get(TunerService.class);
        pref.setMin(-10);
        pref.setMax(10);
        pref.setSeekBarIncrement(1);
        pref.setShowSeekBarValue(true);
        pref.setUpdatesContinuously(true);
        pref.setValue(tuner.getValue(key, 0));
        pref.setOnPreferenceChangeListener((preference, value) -> {
            tuner.setValue(key, (int) value);
            return true;
        });
    }

    private void setupNetworkLabel(String key) {
        EditTextPreference pref = findPreference(key);
        if (pref == null) return;
        TunerService tuner = Dependency.get(TunerService.class);
        pref.setText(NetworkTypeLabels.normalize(tuner.getValue(key)));
        pref.setSummaryProvider((Preference.SummaryProvider<EditTextPreference>) preference -> {
            String label = NetworkTypeLabels.normalize(preference.getText());
            return label != null ? label : getString(R.string.status_bar_network_label_default);
        });
        pref.setOnBindEditTextListener(input -> {
            input.setSingleLine(true);
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            input.setFilters(new InputFilter[] {
                    new InputFilter.LengthFilter(NetworkTypeLabels.MAX_LENGTH)
            });
            input.setSelection(input.length());
        });
        pref.setOnPreferenceChangeListener((preference, value) -> {
            tuner.setValue(key, NetworkTypeLabels.normalize((String) value));
            return true;
        });
    }

    private void updateImsPreviews() {
        StatusBarSwitch voNr = findPreference("vonr");
        StatusBarSwitch voLte = findPreference("volte");
        StatusBarSwitch voWifi = findPreference("vowifi");
        if (voNr == null || voLte == null || voWifi == null) return;
        boolean colorOs = Settings.System.getIntForUser(requireContext().getContentResolver(),
                BaseImsStatusBarIconViewModel.COLOROS_IMS_ICONS, 1, UserHandle.USER_CURRENT) != 0;
        boolean vo5g = colorOs && getResources().getBoolean(R.bool.config_useVo5gIcon);
        voLte.setPreviewIcon(colorOs ? R.drawable.ic_statusbar_volte_tuner
                : R.drawable.ic_statusbar_volte_tuner_classic, !colorOs);
        voWifi.setPreviewIcon(colorOs ? R.drawable.ic_statusbar_vowifi_tuner
                : R.drawable.ic_statusbar_vowifi_tuner_classic, !colorOs);
        voNr.setPreviewIcon(vo5g ? R.drawable.ic_statusbar_vo5g_tuner : colorOs
                ? R.drawable.ic_statusbar_vonr_tuner : R.drawable.ic_statusbar_vonr_tuner_classic,
                !colorOs);
        voNr.setTitle(vo5g ? R.string.status_bar_vo5g : R.string.status_bar_vonr_icon_title);
    }

    private static boolean isVoiceCapable(Context context) {
        TelephonyManager telephony =
                (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
        return telephony != null && telephony.isVoiceCapable();
    }

    private static boolean hasVibrator(Context context) {
        Vibrator vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
        if (vibrator == null || !vibrator.hasVibrator()) {
            return false;
        }
        return true;
    }

    private void removeMobilePreferences() {
        String[] mobileKeys = new String[] {
                "mobile",
                "system:data_disabled_icon",
                "call_strength",
                "roaming",
                "system:show_fourg_icon",
                "system:show_fiveg_for_fourg_icon",
                "system:five_g_icon_style",
                "system:status_bar_small_network_type",
                HORIZONTAL_OFFSET,
                VERTICAL_OFFSET,
                NetworkTypeLabels.FOUR_G,
                NetworkTypeLabels.FIVE_G,
                "volte",
                "vonr",
                "vowifi"
        };

        PreferenceScreen screen = getPreferenceScreen();
        for (String key : mobileKeys) {
            Preference pref = findPreference(key);
            if (pref != null) {
                screen.removePreference(pref);
            }
        }
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        mMetricsLogger = new MetricsLogger();
    }

    @Override
    public void onResume() {
        super.onResume();
        updateImsPreviews();
        mMetricsLogger.visibility(MetricsEvent.TUNER, true);
    }

    @Override
    public void onPause() {
        super.onPause();
        mMetricsLogger.visibility(MetricsEvent.TUNER, false);
    }
}
