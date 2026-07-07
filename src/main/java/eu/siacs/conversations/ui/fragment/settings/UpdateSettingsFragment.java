package eu.siacs.conversations.ui.fragment.settings;

import android.os.Bundle;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.preference.Preference;

import eu.siacs.conversations.R;
import eu.siacs.conversations.updater.UpdateManager;

public class UpdateSettingsFragment extends XmppPreferenceFragment {

    private static final String CHECK_FOR_UPDATES_NOW = "check_for_updates_now";

    @Override
    public void onCreatePreferences(@Nullable Bundle savedInstanceState, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.preferences_updates, rootKey);
        final var checkNow = findPreference(CHECK_FOR_UPDATES_NOW);
        if (checkNow == null) {
            throw new IllegalStateException(
                    "The preference resource file is missing some preferences");
        }
        checkNow.setOnPreferenceClickListener(this::onCheckNowClicked);
    }

    private boolean onCheckNowClicked(final Preference preference) {
        Toast.makeText(requireContext(), R.string.update_checking, Toast.LENGTH_SHORT).show();
        UpdateManager.checkForUpdates(
                requireContext(),
                true,
                new UpdateManager.Listener() {
                    @Override
                    public void onUpdateAvailable(final long remoteVersionCode) {
                        if (isAdded()) {
                            UpdateManager.showUpdateDialog(requireActivity(), remoteVersionCode);
                        }
                    }

                    @Override
                    public void onUpToDate() {
                        if (isAdded()) {
                            Toast.makeText(
                                            requireContext(),
                                            getString(
                                                    R.string.update_up_to_date,
                                                    getString(R.string.app_name)),
                                            Toast.LENGTH_LONG)
                                    .show();
                        }
                    }

                    @Override
                    public void onCheckFailed() {
                        if (isAdded()) {
                            Toast.makeText(
                                            requireContext(),
                                            R.string.update_check_failed,
                                            Toast.LENGTH_LONG)
                                    .show();
                        }
                    }
                });
        return true;
    }

    @Override
    public void onStart() {
        super.onStart();
        requireActivity().setTitle(R.string.pref_title_updates);
    }
}
