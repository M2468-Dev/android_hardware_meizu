/* SPDX-License-Identifier: Apache-2.0 */
package org.lineageos.meizu.doze;

import android.content.Context;
import android.hardware.display.AmbientDisplayConfiguration;
import android.os.Bundle;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import androidx.preference.ListPreference;
import androidx.preference.PreferenceScreen;

import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity;
import com.android.settingslib.widget.MainSwitchPreference;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;

public final class DozeSettingsActivity extends CollapsingToolbarBaseActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(com.android.settingslib.collapsingtoolbar.R.id.content_frame,
                            new DozeSettingsFragment())
                    .commit();
        }
    }

    public static final class DozeSettingsFragment extends SettingsBasePreferenceFragment {
        private static final String BRIGHTNESS_PROP = "persist.sys.meizu.aod_light_mode";

        private MainSwitchPreference mAlwaysOn;
        private ListPreference mBrightness;

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            Context context = requireContext();
            PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(context);
            setPreferenceScreen(screen);

            mAlwaysOn = new MainSwitchPreference(context);
            mAlwaysOn.setKey(Settings.Secure.DOZE_ALWAYS_ON);
            mAlwaysOn.setPersistent(false);
            mAlwaysOn.setTitle(R.string.always_on_display);
            mAlwaysOn.setOnPreferenceChangeListener((preference, value) ->
                    Settings.Secure.putInt(context.getContentResolver(),
                            Settings.Secure.DOZE_ALWAYS_ON, (boolean) value ? 1 : 0));
            screen.addPreference(mAlwaysOn);

            mBrightness = new ListPreference(context);
            mBrightness.setKey("aod_brightness");
            mBrightness.setPersistent(false);
            mBrightness.setTitle(R.string.aod_brightness);
            mBrightness.setDialogTitle(R.string.aod_brightness);
            mBrightness.setEntries(new CharSequence[] {getText(R.string.brightness_low),
                    getText(R.string.brightness_high)});
            mBrightness.setEntryValues(new String[] {"0", "1"});
            mBrightness.setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance());
            mBrightness.setOnPreferenceChangeListener((preference, value) -> {
                try {
                    SystemProperties.set(BRIGHTNESS_PROP, (String) value);
                    return true;
                } catch (RuntimeException e) {
                    Log.e("MeizuDoze", "Failed to save AOD brightness", e);
                    Toast.makeText(context, R.string.brightness_save_failed, Toast.LENGTH_SHORT)
                            .show();
                    return false;
                }
            });
            screen.addPreference(mBrightness);
        }

        @Override
        public void onResume() {
            super.onResume();
            Context context = requireContext();
            int user = UserHandle.myUserId();
            AmbientDisplayConfiguration config = new AmbientDisplayConfiguration(context);
            boolean available = config.alwaysOnAvailableForUser(user)
                    && !context.getSystemService(UserManager.class)
                            .hasUserRestriction(UserManager.DISALLOW_AMBIENT_DISPLAY);
            mAlwaysOn.setEnabled(available && Settings.Secure.getInt(context.getContentResolver(),
                    Settings.Secure.DOZE_ENABLED, 1) != 0);
            mAlwaysOn.setChecked(config.alwaysOnEnabled(user));
            mBrightness.setEnabled(available);
            mBrightness.setValue(SystemProperties.get(BRIGHTNESS_PROP, "0"));
        }
    }
}
