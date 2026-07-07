package eu.siacs.conversations.ui.fragment.settings;

import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.preference.ListPreference;
import androidx.preference.SwitchPreferenceCompat;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.R;
import eu.siacs.conversations.persistance.FileBackend;
import eu.siacs.conversations.utils.UIHelper;

public class AttachmentsSettingsFragment extends XmppPreferenceFragment {

    private SwitchPreferenceCompat hideFromGallery;

    private final ActivityResultLauncher<Intent> manageAllFilesLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.StartActivityForResult(),
                    result -> onReturnedFromManageAllFiles());

    @Override
    public void onCreatePreferences(@Nullable Bundle savedInstanceState, @Nullable String rootKey) {
        setPreferencesFromResource(R.xml.preferences_attachments, rootKey);
        final ListPreference autoAcceptFileSize = findPreference(AppSettings.AUTO_ACCEPT_FILE_SIZE);
        if (autoAcceptFileSize == null) {
            throw new IllegalStateException("The preference resource file is missing preferences");
        }
        setValues(
                autoAcceptFileSize,
                R.array.file_size_values,
                value -> {
                    if (value <= 0) {
                        return getString(R.string.never);
                    } else {
                        return UIHelper.filesizeToString(value);
                    }
                });
        hideFromGallery = findPreference(AppSettings.HIDE_FROM_GALLERY);
        if (hideFromGallery != null) {
            hideFromGallery.setOnPreferenceChangeListener(this::onHideFromGalleryChange);
        }
    }

    private boolean onHideFromGalleryChange(
            final androidx.preference.Preference preference, final Object newValue) {
        final boolean enable = Boolean.TRUE.equals(newValue);
        if (enable && !hasAllFilesAccess()) {
            // Don't persist the ON state yet — wait until permission
            // returns and re-apply via onReturnedFromManageAllFiles.
            promptForAllFilesAccess();
            return false;
        }
        FileBackend.applyHideFromGallery(
                requireContext().getApplicationContext(), enable);
        return true;
    }

    private static boolean hasAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        // Pre-R the legacy storage flag is honoured and direct File
        // writes work without the special permission.
        return true;
    }

    private void promptForAllFilesAccess() {
        new MaterialAlertDialogBuilder(requireActivity())
                .setTitle(R.string.all_files_access_title)
                .setMessage(R.string.all_files_access_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(
                        R.string.grant,
                        (d, w) -> {
                            try {
                                final Intent intent =
                                        new Intent(
                                                Settings
                                                        .ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                                intent.setData(
                                        Uri.parse(
                                                "package:"
                                                        + requireContext().getPackageName()));
                                manageAllFilesLauncher.launch(intent);
                            } catch (final Exception e) {
                                // Fallback: open the generic settings page if the
                                // package-specific deep link isn't supported.
                                try {
                                    manageAllFilesLauncher.launch(
                                            new Intent(
                                                    Settings
                                                            .ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                                } catch (final Exception ignored) {
                                    Toast.makeText(
                                                    requireContext(),
                                                    R.string.no_application_found,
                                                    Toast.LENGTH_LONG)
                                            .show();
                                }
                            }
                        })
                .show();
    }

    private void onReturnedFromManageAllFiles() {
        if (hideFromGallery == null) return;
        if (hasAllFilesAccess()) {
            FileBackend.applyHideFromGallery(
                    requireContext().getApplicationContext(), true);
            // Persist the now-applied ON state via the framework so
            // dependent UI / shared prefs stay in sync.
            hideFromGallery.setChecked(true);
        } else {
            // User backed out without granting. Surface why nothing
            // happened so the toggle doesn't look broken.
            Toast.makeText(
                            requireContext(),
                            R.string.all_files_access_required,
                            Toast.LENGTH_LONG)
                    .show();
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        requireActivity().setTitle(R.string.pref_attachments);
    }
}
