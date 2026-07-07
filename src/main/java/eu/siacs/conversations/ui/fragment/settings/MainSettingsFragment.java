package eu.siacs.conversations.ui.fragment.settings;

import android.content.Intent;
import android.os.Bundle;

import androidx.annotation.Nullable;

import eu.siacs.conversations.BuildConfig;
import eu.siacs.conversations.R;
import eu.siacs.conversations.ui.AboutActivity;

public class MainSettingsFragment extends XmppPreferenceFragment {

    @Override
    public void onCreatePreferences(@Nullable Bundle savedInstanceState, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.preferences_main, rootKey);
        final var about = findPreference("about");
        final var connection = findPreference("connection");
        if (about == null || connection == null) {
            throw new IllegalStateException(
                    "The preference resource file is missing some preferences");
        }
        about.setTitle(getString(R.string.title_activity_about_x, BuildConfig.APP_NAME));
        about.setSummary(String.format("versionCode %s", BuildConfig.BASE_VERSION_CODE));
        about.setOnPreferenceClickListener(preference -> {
            startActivity(new Intent(requireContext(), AboutActivity.class));
            return true;
        });
        if (ConnectionSettingsFragment.hideChannelDiscovery()) {
            connection.setSummary(R.string.pref_connection_summary);
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        requireActivity().setTitle(R.string.title_activity_settings);
    }
}
