package eu.siacs.conversations.ui.fragment.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.util.Log;

import androidx.annotation.ArrayRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentManager;
import androidx.preference.EditTextPreference;
import androidx.preference.EditTextPreferenceDialogFragmentCompat;
import androidx.preference.ListPreference;
import androidx.preference.ListPreferenceDialogFragmentCompat;
import androidx.preference.MultiSelectListPreference;
import androidx.preference.MultiSelectListPreferenceDialogFragmentCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import com.google.common.base.Function;
import com.google.common.base.Strings;
import com.google.common.primitives.Ints;

import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.ui.Activities;
import eu.siacs.conversations.ui.XmppActivity;
import eu.siacs.conversations.utils.TimeFrameUtils;

public abstract class XmppPreferenceFragment extends PreferenceFragmentCompat {

    private final SharedPreferences.OnSharedPreferenceChangeListener
            sharedPreferenceChangeListener =
                    (sharedPreferences, key) -> {
                        if (key == null) {
                            return;
                        }
                        if (isAdded()) {
                            onSharedPreferenceChanged(key);
                        }
                    };

    protected void onSharedPreferenceChanged(@NonNull String key) {
        Log.d(Config.LOGTAG, "onSharedPreferenceChanged(" + key + ")");
    }

    // The preference row that last took us into a sub-screen. We re-focus it
    // when the user comes back, so the keyboard highlight lands on the submenu
    // they just left instead of jumping to the top of the list.
    private Preference lastClickedFragmentPreference;
    // Adapter position of the row that had keyboard/trackpad focus when we left
    // (captured in onPause). Lets us restore the highlight after returning from
    // ANY launched screen — including ones that start an Activity (e.g. About),
    // which never reach onPreferenceTreeClick.
    private int lastFocusedAdapterPosition =
            androidx.recyclerview.widget.RecyclerView.NO_POSITION;

    public void onBackendConnected() {}

    @Override
    public boolean onPreferenceTreeClick(@NonNull final Preference preference) {
        if (preference.getFragment() != null) {
            this.lastClickedFragmentPreference = preference;
        }
        return super.onPreferenceTreeClick(preference);
    }

    private void restoreFocusToLastPreference() {
        final androidx.recyclerview.widget.RecyclerView list = getListView();
        if (list == null) {
            return;
        }
        // Prefer the row that actually had focus when we left (covers About and
        // every other Activity/dialog preference); fall back to the last clicked
        // fragment-navigation preference if focus wasn't captured.
        int position = this.lastFocusedAdapterPosition;
        if (position == androidx.recyclerview.widget.RecyclerView.NO_POSITION
                && this.lastClickedFragmentPreference != null
                && list.getAdapter()
                        instanceof androidx.preference.PreferenceGroupAdapter groupAdapter) {
            position = groupAdapter.getPreferenceAdapterPosition(
                    this.lastClickedFragmentPreference);
        }
        if (position == androidx.recyclerview.widget.RecyclerView.NO_POSITION) {
            return;
        }
        final int target = position;
        list.post(
                () -> {
                    list.scrollToPosition(target);
                    list.post(
                            () -> {
                                final var holder =
                                        list.findViewHolderForAdapterPosition(target);
                                // requestFocus is a no-op in touch mode, so a
                                // touch user never gets a spurious highlight.
                                if (holder != null) {
                                    holder.itemView.requestFocus();
                                }
                            });
                });
    }

    @Override
    public void onViewCreated(
            @NonNull final android.view.View view,
            @Nullable final android.os.Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        // Stop the preference list from lighting up entirely under the keyboard's
        // default focus highlight.
        Activities.disableFocusHighlight(view);
    }

    @Override
    public void onDisplayPreferenceDialog(@NonNull Preference preference) {
        super.onDisplayPreferenceDialog(preference);
        // After super shows the dialog fragment, apply our themed background
        final FragmentManager fm = getParentFragmentManager();
        fm.executePendingTransactions();
        final DialogFragment df = (DialogFragment) fm.findFragmentByTag(
                "androidx.preference.PreferenceFragment.DIALOG");
        if (df != null && df.getDialog() != null && df.getDialog().getWindow() != null) {
            applyDialogBackground(df);
        } else if (df != null) {
            df.getLifecycle().addObserver(new androidx.lifecycle.LifecycleEventObserver() {
                @Override
                public void onStateChanged(@NonNull androidx.lifecycle.LifecycleOwner source,
                        @NonNull androidx.lifecycle.Lifecycle.Event event) {
                    if (event == androidx.lifecycle.Lifecycle.Event.ON_START) {
                        applyDialogBackground(df);
                        source.getLifecycle().removeObserver(this);
                    }
                }
            });
        }
    }

    private void applyDialogBackground(DialogFragment df) {
        if (df.getDialog() == null || df.getDialog().getWindow() == null) return;
        final int bgColor = com.google.android.material.color.MaterialColors.getColor(
                requireContext(),
                com.google.android.material.R.attr.colorSurfaceContainerHigh,
                Activities.isNightMode(requireContext())
                        ? ContextCompat.getColor(requireContext(), R.color.dialog_surface_dark)
                        : ContextCompat.getColor(requireContext(), R.color.dialog_surface_light));
        final float density = getResources().getDisplayMetrics().density;
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(28 * density);
        df.getDialog().getWindow().setBackgroundDrawable(bg);
        focusCheckedListItem(df.getDialog());
    }

    /** For a single/multi-choice preference dialog opened with the keyboard,
     *  start the D-pad highlight on the currently-selected item rather than the
     *  top of the list. No-op in touch mode (no highlight is shown there). The
     *  list is created lazily when the dialog shows, so retry until it exists. */
    private void focusCheckedListItem(final android.app.Dialog dialog) {
        if (!(dialog instanceof androidx.appcompat.app.AlertDialog alert)) {
            return;
        }
        final android.view.Window window = dialog.getWindow();
        if (window == null) {
            return;
        }
        window.getDecorView()
                .post(
                        new Runnable() {
                            int tries = 0;

                            @Override
                            public void run() {
                                final android.widget.ListView list = alert.getListView();
                                if (list == null) {
                                    if (tries++ < 10) {
                                        window.getDecorView().postDelayed(this, 16);
                                    }
                                    return;
                                }
                                if (list.isInTouchMode()) {
                                    return;
                                }
                                int position = list.getCheckedItemPosition();
                                if (position == android.widget.ListView.INVALID_POSITION) {
                                    // Multi-choice: highlight the first checked entry.
                                    final android.util.SparseBooleanArray checked =
                                            list.getCheckedItemPositions();
                                    if (checked != null) {
                                        for (int i = 0; i < checked.size(); i++) {
                                            if (checked.valueAt(i)) {
                                                position = checked.keyAt(i);
                                                break;
                                            }
                                        }
                                    }
                                }
                                if (position >= 0) {
                                    list.requestFocus();
                                    list.setSelection(position);
                                }
                            }
                        });
    }

    @Override
    public void onResume() {
        super.onResume();
        final var sharedPreferences = getPreferenceManager().getSharedPreferences();
        if (sharedPreferences != null) {
            sharedPreferences.registerOnSharedPreferenceChangeListener(
                    this.sharedPreferenceChangeListener);
        }
        final var xmppActivity = requireXmppActivity();
        if (xmppActivity.xmppConnectionService != null) {
            this.onBackendConnected();
        }
        restoreFocusToLastPreference();
    }

    @Override
    public void onPause() {
        super.onPause();
        // Remember which row had focus so the highlight returns when we come back
        // (e.g. from the About activity).
        final androidx.recyclerview.widget.RecyclerView list = getListView();
        if (list != null) {
            final android.view.View focused = list.getFocusedChild();
            if (focused != null) {
                final var holder = list.findContainingViewHolder(focused);
                if (holder != null) {
                    this.lastFocusedAdapterPosition = holder.getBindingAdapterPosition();
                }
            }
        }
        final var sharedPreferences = getPreferenceManager().getSharedPreferences();
        if (sharedPreferences != null) {
            sharedPreferences.unregisterOnSharedPreferenceChangeListener(
                    this.sharedPreferenceChangeListener);
        }
    }

    protected void reconnectAccounts() {
        final var service = requireService();
        for (final Account account : service.getAccounts()) {
            if (account.isEnabled()) {
                service.reconnectAccountInBackground(account);
            }
        }
    }

    protected XmppActivity requireXmppActivity() {
        final var activity = requireActivity();
        if (activity instanceof XmppActivity xmppActivity) {
            return xmppActivity;
        }
        throw new IllegalStateException();
    }

    protected XmppConnectionService requireService() {
        final var xmppActivity = requireXmppActivity();
        final var service = xmppActivity.xmppConnectionService;
        if (service != null) {
            return service;
        }
        throw new IllegalStateException();
    }

    protected void runOnUiThread(final Runnable runnable) {
        requireActivity().runOnUiThread(runnable);
    }

    protected static String timeframeValueToName(final Context context, final int value) {
        if (value == 0) {
            return context.getString(R.string.never);
        } else {
            return TimeFrameUtils.resolve(context, 1000L * value);
        }
    }

    protected void setValues(
            final ListPreference listPreference,
            @ArrayRes int resId,
            final Function<Integer, String> valueToName) {
        final int[] choices = getResources().getIntArray(resId);
        final CharSequence[] entries = new CharSequence[choices.length];
        final CharSequence[] entryValues = new CharSequence[choices.length];
        for (int i = 0; i < choices.length; ++i) {
            final int value = choices[i];
            entryValues[i] = String.valueOf(choices[i]);
            entries[i] = valueToName.apply(value);
        }
        listPreference.setEntries(entries);
        listPreference.setEntryValues(entryValues);
        listPreference.setSummaryProvider(
                new Preference.SummaryProvider<ListPreference>() {
                    @Nullable
                    @Override
                    public CharSequence provideSummary(@NonNull ListPreference preference) {
                        final Integer value =
                                Ints.tryParse(Strings.nullToEmpty(preference.getValue()));
                        return valueToName.apply(value == null ? 0 : value);
                    }
                });
    }
}
