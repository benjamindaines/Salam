package eu.siacs.conversations.ui.fragment.settings;

import android.os.Bundle;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public class UpSettingsFragment extends XmppPreferenceFragment {

    @Override
    public void onCreatePreferences(@Nullable Bundle savedInstanceState, @Nullable String rootKey) {
        // UnifiedPush Distributor feature removed
    }

    @Override
    public void onBackendConnected() {}

    @Override
    protected void onSharedPreferenceChanged(@NonNull String key) {}
}
