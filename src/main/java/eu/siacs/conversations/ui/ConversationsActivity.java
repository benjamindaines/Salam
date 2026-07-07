/*
 * Copyright (c) 2018, Daniel Gultsch All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without modification,
 * are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 * list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 * this list of conditions and the following disclaimer in the documentation and/or
 * other materials provided with the distribution.
 *
 * 3. Neither the name of the copyright holder nor the names of its contributors
 * may be used to endorse or promote products derived from this software without
 * specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON
 * ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */

package eu.siacs.conversations.ui;

import static eu.siacs.conversations.ui.ConversationFragment.REQUEST_DECRYPT_PGP;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.Toast;
import androidx.annotation.IdRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.databinding.DataBindingUtil;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.common.collect.Iterables;
import de.gultsch.common.MiniUri;
import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.updater.UpdateManager;
import eu.siacs.conversations.crypto.OmemoSetting;
import eu.siacs.conversations.ui.util.AvatarWorkerTask;
import eu.siacs.conversations.databinding.ActivityConversationsBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.entities.Conversational;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.ui.interfaces.OnBackendConnected;
import eu.siacs.conversations.ui.interfaces.OnConversationArchived;
import eu.siacs.conversations.ui.interfaces.OnConversationRead;
import eu.siacs.conversations.ui.interfaces.OnConversationSelected;
import eu.siacs.conversations.ui.interfaces.OnConversationsListItemUpdated;
import eu.siacs.conversations.ui.util.ActivityResult;
import eu.siacs.conversations.ui.util.ConversationMenuConfigurator;
import eu.siacs.conversations.ui.util.MenuDoubleTabUtil;
import eu.siacs.conversations.ui.util.PendingItem;
import eu.siacs.conversations.ui.util.ToolbarUtils;
import eu.siacs.conversations.ui.widget.AccountPickerDialog;
import eu.siacs.conversations.utils.ExceptionHelper;
import eu.siacs.conversations.utils.UIHelper;
import eu.siacs.conversations.xmpp.OnUpdateBlocklist;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import eu.siacs.conversations.ui.StoryViewerActivity;
import eu.siacs.conversations.xmpp.manager.StoryManager;
import android.content.res.ColorStateList;
import eu.siacs.conversations.xmpp.Jid;
import org.openintents.openpgp.util.OpenPgpApi;

public class ConversationsActivity extends QrCodeProcessingActivity
        implements OnConversationSelected,
                OnConversationArchived,
                OnConversationsListItemUpdated,
                OnConversationRead,
                XmppConnectionService.OnAccountUpdate,
                XmppConnectionService.OnConversationUpdate,
                XmppConnectionService.OnRosterUpdate,
                OnUpdateBlocklist,
                XmppConnectionService.OnShowErrorToast {

    public static final String ACTION_VIEW_CONVERSATION = "eu.siacs.conversations.action.VIEW";
    public static final String EXTRA_CONVERSATION = "conversationUuid";
    public static final String EXTRA_DOWNLOAD_UUID = "eu.siacs.conversations.download_uuid";
    public static final String EXTRA_AS_QUOTE = "eu.siacs.conversations.as_quote";
    public static final String EXTRA_NICK = "nick";
    public static final String EXTRA_IS_PRIVATE_MESSAGE = "pm";
    public static final String EXTRA_DO_NOT_APPEND = "do_not_append";
    public static final String EXTRA_HIGHLIGHT_MESSAGE = "highlight_message";
    /** When set on the launch intent, ConversationFragment loads the message
     * (via the same around-uuid path as highlight), then opens the compose
     * input pre-quoted to that message. Used by MediaViewerActivity's reply
     * action — the user goes from the viewer straight into composing a
     * reply to the media's source message. */
    public static final String EXTRA_REPLY_TO_MESSAGE = "reply_to_message";
    /** When set on the launch intent, back press from this activity reopens
     * SearchActivity pre-filled with this term so the user lands back in
     * their search session instead of being kicked to whatever was below
     * ConversationsActivity in the task. */
    public static final String EXTRA_BACK_TO_SEARCH_TERM = "back_to_search_term";
    /** Companion to EXTRA_BACK_TO_SEARCH_TERM: the conversation UUID the
     * original SearchActivity was scoped to (null when search was opened
     * from the overview). Passed back to the relaunched SearchActivity
     * so its session context survives the round-trip; without it the
     * relaunched instance would think it's a fresh overview search and
     * wipe the chat-scoped session. */
    public static final String EXTRA_BACK_TO_SEARCH_CONV = "back_to_search_conv";
    /** When true on the launch intent, ConversationsActivity should pop any
     * chat fragment off the back stack and reveal the overview. Used by
     * SearchActivity.navigateBackToOrigin in scenario 1 (search opened
     * from overview): after back-from-search the highlighted chat must
     * be cleared so the user lands on the chat list. */
    public static final String EXTRA_SHOW_OVERVIEW = "show_overview";
    public static final String EXTRA_POST_INIT_ACTION = "post_init_action";
    public static final String POST_ACTION_RECORD_VOICE = "record_voice";
    public static final String EXTRA_TYPE = "type";
    /** When true on a share-into-conversation intent, ConversationFragment
     * drops a single image/video URI straight into the media preview without
     * re-launching the in-app editor. Used by MediaViewerActivity after the
     * user has already finished editing in Scribble / VideoEditor — re-opening
     * the editor on arrival would be surprising. */
    public static final String EXTRA_SKIP_EDITOR = "skip_editor";

    private static final List<String> VIEW_AND_SHARE_ACTIONS =
            Arrays.asList(
                    ACTION_VIEW_CONVERSATION, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE);

    public static final int REQUEST_OPEN_MESSAGE = 0x9876;
    public static final int REQUEST_PLAY_PAUSE = 0x5432;

    // secondary fragment (when holding the conversation, must be initialized before refreshing the
    // overview fragment
    private static final @IdRes int[] FRAGMENT_ID_NOTIFICATION_ORDER = {
        R.id.secondary_fragment, R.id.main_fragment
    };
    private final PendingItem<Intent> pendingViewIntent = new PendingItem<>();
    private final PendingItem<ActivityResult> postponedActivityResult = new PendingItem<>();
    private ActivityConversationsBinding binding;
    private boolean mActivityPaused = true;
    // Original window soft-input STATE bits, saved when processViewIntent forces
    // STATE_VISIBLE to carry the keyboard across a forward navigation into a chat;
    // restored (and cleared) once the window regains focus. Null when not armed.
    private Integer savedSoftInputState;
    // Set when the user opened this activity by tapping a search result;
    // back press reopens SearchActivity pre-filled with this query so the
    // user lands back in their search session. Null when not in that flow.
    private String backToSearchTerm;
    // Conversation scope the search was opened from (null = overview).
    // Propagated to the relaunched SearchActivity so its session context
    // doesn't degrade to null mid-round-trip.
    private String backToSearchConvUuid;
    private androidx.activity.OnBackPressedCallback backToSearchCallback;
    // Lower-priority back-press handler that walks the filter tabs
    // leftward (Stories → Group → Direct → exit) when nothing higher-
    // priority claims the back press.
    private androidx.activity.OnBackPressedCallback tabBackCallback;
    // Highest-priority back-press handler: while the inline search bar
    // is visible, the first back press is consumed by the system to
    // close the IME; the next press hits the dispatcher and we use it
    // to close the search bar before any other callback gets a chance.
    private androidx.activity.OnBackPressedCallback searchCloseCallback;
    // Two-pane only: enabled while the conversation pane's message field holds
    // keyboard focus. Back releases that focus to the chat list so type-to-search
    // works instead of keystrokes going into the still-focused compose box.
    private androidx.activity.OnBackPressedCallback composeFocusBackCallback;
    // Remembers the conversation a single-pane chat was opened from, so that
    // when the FragmentManager pops the chat off the back stack (Back button /
    // predictive-back gesture — which bypass our OnBackPressedCallbacks) we can
    // re-highlight that row instead of letting focus default onto the first one.
    private String lastOpenedConversationUuid;
    private StoriesFragment storiesFragment;
    private ConversationsOverviewFragment overviewFragmentInstance;
    private static final String STATE_TAB_POSITION = "tab_position";
    private int previousTabPosition = 0;
    // True while filter tabs are being (re)built, so the listener ignores the
    // auto-selection TabLayout fires mid-construction.
    private boolean tabsBuilding = false;
    // Keyboard tab-switch debounce: while a Left/Right-triggered tab change is
    // still animating (slide-out 120ms + slide-in 120ms), further Left/Right
    // presses are ignored so a fast press doesn't skip across several tabs.
    private boolean keyboardTabSwitchInProgress = false;
    private static final long TAB_SWITCH_LOCK_MS = 425L;
    // On first launch (hardware-keyboard use) put focus on the selected filter
    // tab rather than letting it default onto the first chat row. Cleared once
    // it actually lands (only happens in non-touch mode).
    private boolean pendingInitialTabFocus = true;

    private static boolean isViewOrShareIntent(Intent i) {
        Log.d(Config.LOGTAG, "action: " + (i == null ? null : i.getAction()));
        return i != null
                && VIEW_AND_SHARE_ACTIONS.contains(i.getAction())
                && i.hasExtra(EXTRA_CONVERSATION);
    }

    private static Intent createLauncherIntent(Context context) {
        final Intent intent = new Intent(context, ConversationsActivity.class);
        intent.setAction(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_LAUNCHER);
        return intent;
    }

    // Set when refreshUiReal() was suppressed because the chat list was
    // mid-gesture. The fragment replays it via onChatListInteractionFinished()
    // the moment the finger lifts.
    private boolean pendingRefreshUiReal = false;

    @Override
    protected void refreshUiReal() {
        // While the user is mid-swipe on the chat list, freeze ALL of the
        // activity's UI churn — not just the fragment's own refresh().
        // invalidateActionBarTitle() → updateFilterTabs() → fragment.setFilter()
        // calls conversationsAdapter.notifyDataSetChanged() directly, which
        // rebuilds the list out from under the in-flight swipe (the row
        // snaps back to 0 in onBindViewHolder, then onChildDraw drags it
        // back to the finger = the flicker). Deferring the whole pass keeps
        // the list byte-for-byte stable until the finger lifts; the fragment
        // calls onChatListInteractionFinished() then to replay it.
        final var overview = getOverviewFragment();
        if (overview != null && overview.isListInteractionActive()) {
            pendingRefreshUiReal = true;
            return;
        }
        invalidateOptionsMenu();
        invalidateActionBarTitle();
        for (@IdRes int id : FRAGMENT_ID_NOTIFICATION_ORDER) {
            refreshFragment(id);
        }
        // Also refresh stories fragment if visible
        if (storiesFragment != null && storiesFragment.isAdded() && !storiesFragment.isHidden()) {
            storiesFragment.refresh();
        }
        // Refresh overview if visible
        if (overviewFragmentInstance != null && overviewFragmentInstance.isAdded() && !overviewFragmentInstance.isHidden()) {
            overviewFragmentInstance.refresh();
        }
    }

    @Override
    protected void onBackendConnected() {
        xmppConnectionService.getNotificationService().setIsInForeground(true);
        final Intent intent = pendingViewIntent.pop();
        if (intent != null) {
            if (processViewIntent(intent)) {
                if (binding.secondaryFragment != null) {
                    notifyFragmentOfBackendConnected(R.id.main_fragment);
                }
                invalidateActionBarTitle();
                return;
            }
        }
        for (@IdRes int id : FRAGMENT_ID_NOTIFICATION_ORDER) {
            notifyFragmentOfBackendConnected(id);
        }

        final ActivityResult activityResult = postponedActivityResult.pop();
        if (activityResult != null) {
            handleActivityResult(activityResult);
        }

        invalidateActionBarTitle();
        if (binding.secondaryFragment != null
                && ConversationFragment.getConversation(this) == null) {
            final var conversation = ConversationsOverviewFragment.getSuggestion(this);
            openConversationOrCatch(conversation, null);
        }
        showDialogsIfMainIsOverview();

        for (final var account : xmppConnectionService.getAccounts()) {
            try {
                final var connection = account.getXmppConnection();
                if (connection != null) {
                    final List<Conversation> conversations = xmppConnectionService.getConversations();
                    xmppConnectionService.internalPingExecutor.schedule(
                            () -> connection.getManager(StoryManager.class)
                                    .fetchStoriesForConversations(conversations),
                            2, TimeUnit.SECONDS);
                }
            } catch (final Exception ignored) {}
        }
    }

    private void showDialogsIfMainIsOverview() {
        if (xmppConnectionService == null) {
            return;
        }
        final Fragment fragment = getSupportFragmentManager().findFragmentById(R.id.main_fragment);
        if (fragment instanceof ConversationsOverviewFragment && !fragment.isHidden()) {
            if (ExceptionHelper.checkForCrash(this)) {
                return;
            }
            if (openBatteryOptimizationDialogIfNeeded()) {
                return;
            }
            requestNotificationPermissionIfNeeded();
            checkForAppUpdateIfNeeded();
        }
    }

    private boolean appUpdateChecked = false;

    private void checkForAppUpdateIfNeeded() {
        // Only once per activity instance: showDialogsIfMainIsOverview() also runs
        // on every back-stack change (e.g. returning from a chat), and we only want
        // to prompt when the app is freshly opened, not on in-app navigation.
        if (appUpdateChecked) {
            return;
        }
        appUpdateChecked = true;
        final var appSettings = new AppSettings(this);
        // The scheduled check (e.g. daily) is the only prompt trigger: when it
        // runs and finds a newer version it offers it once. Cancelling just
        // dismisses — there's no per-launch re-offer and no snooze, so the next
        // due check re-asks. (The pending version/URL is still persisted for the
        // download itself and the manual check in settings.)
        if (!UpdateManager.shouldCheckNow(this, appSettings)) {
            return;
        }
        UpdateManager.checkForUpdates(
                this,
                false,
                new UpdateManager.Listener() {
                    @Override
                    public void onUpdateAvailable(final long remoteVersionCode) {
                        if (isFinishing() || isDestroyed()) {
                            return;
                        }
                        UpdateManager.showUpdateDialog(
                                ConversationsActivity.this, remoteVersionCode);
                    }

                    @Override
                    public void onUpToDate() {}

                    @Override
                    public void onCheckFailed() {}
                });
    }

    private String getBatteryOptimizationPreferenceKey() {
        @SuppressLint("HardwareIds")
        String device = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
        return "show_battery_optimization" + (device == null ? "" : device);
    }

    private void setNeverAskForBatteryOptimizationsAgain() {
        getPreferences().edit().putBoolean(getBatteryOptimizationPreferenceKey(), false).apply();
    }

    private boolean openBatteryOptimizationDialogIfNeeded() {
        if (isOptimizingBattery()
                && getPreferences().getBoolean(getBatteryOptimizationPreferenceKey(), true)) {
            final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this);
            builder.setTitle(R.string.battery_optimizations_enabled);
            builder.setMessage(
                    getString(
                            R.string.battery_optimizations_enabled_dialog,
                            getString(R.string.app_name_display)));
            builder.setPositiveButton(
                    R.string.next,
                    (dialog, which) -> {
                        final Intent intent =
                                new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                        final Uri uri = Uri.parse("package:" + getPackageName());
                        intent.setData(uri);
                        try {
                            startActivityForResult(intent, REQUEST_BATTERY_OP);
                        } catch (final ActivityNotFoundException e) {
                            Toast.makeText(
                                            this,
                                            R.string.device_does_not_support_battery_op,
                                            Toast.LENGTH_SHORT)
                                    .show();
                        }
                    });
            builder.setOnDismissListener(dialog -> setNeverAskForBatteryOptimizationsAgain());
            final AlertDialog dialog = builder.create();
            dialog.setCanceledOnTouchOutside(false);
            dialog.show();
            return true;
        }
        return false;
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[] {Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_POST_NOTIFICATION);
        }
    }

    private void notifyFragmentOfBackendConnected(@IdRes int id) {
        final Fragment fragment = getSupportFragmentManager().findFragmentById(id);
        if (fragment instanceof OnBackendConnected callback) {
            callback.onBackendConnected();
        }
    }

    private void refreshFragment(@IdRes int id) {
        final Fragment fragment = getSupportFragmentManager().findFragmentById(id);
        if (fragment instanceof XmppFragment xmppFragment && xmppFragment.isAdded()) {
            xmppFragment.refresh();
        }
    }

    private boolean processViewIntent(final Intent intent) {
        final String uuid = intent.getStringExtra(EXTRA_CONVERSATION);
        final Conversation conversation =
                uuid != null ? xmppConnectionService.findConversationByUuidReliable(uuid) : null;
        if (conversation == null) {
            Log.d(Config.LOGTAG, "unable to view conversation with uuid:" + uuid);
            return false;
        }
        // Clear any active search session when a chat is opened outside
        // the search flow. EXTRA_HIGHLIGHT_MESSAGE is the marker for a
        // sanctioned search jump (which must preserve the session);
        // every other path — notification tap, list selection,
        // share-target, etc. — counts as the user leaving their search
        // context. Disables the back-to-search callback at the same
        // time so back from the new chat goes straight to overview
        // instead of looping through SearchActivity.
        if (!intent.hasExtra(EXTRA_HIGHLIGHT_MESSAGE)) {
            final String session = SearchActivity.getSessionContextUuid();
            if (!java.util.Objects.equals(session, uuid)) {
                clearSearchSession();
            }
        }
        // Opening a chat from another screen (contact search, notification, share)
        // is a cross-activity forward navigation: the one-shot showSoftInput in the
        // fragment's auto-open races the transition and is dropped (the window is
        // declared stateUnchanged), so "Direct chat" users land with no keyboard.
        // Ask the window to show the IME on its upcoming focus gain instead — the
        // system honours that across the transition. onWindowFocusChanged restores
        // the original state so it doesn't linger to the overview / other screens.
        if (new AppSettings(this).isOpenKeyboardOnChat()) {
            final android.view.Window window = getWindow();
            final int mode = window.getAttributes().softInputMode;
            this.savedSoftInputState =
                    mode & android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE;
            window.setSoftInputMode(
                    (mode & ~android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE)
                            | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        openConversation(conversation, intent.getExtras());
        return true;
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (grantResults.length > 0) {
            if (grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                switch (requestCode) {
                    case REQUEST_OPEN_MESSAGE:
                        refreshUiReal();
                        ConversationFragment.openPendingMessage(this);
                        break;
                    case REQUEST_PLAY_PAUSE:
                        ConversationFragment.startStopPending(this);
                        break;
                }
            }
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, final Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        ActivityResult activityResult = ActivityResult.of(requestCode, resultCode, data);
        if (xmppConnectionService != null) {
            handleActivityResult(activityResult);
        } else {
            this.postponedActivityResult.push(activityResult);
        }
    }

    private void handleActivityResult(final ActivityResult activityResult) {
        if (activityResult.resultCode == AppCompatActivity.RESULT_OK) {
            handlePositiveActivityResult(activityResult.requestCode, activityResult.data);
        } else {
            handleNegativeActivityResult(activityResult.requestCode);
        }
        if (activityResult.requestCode == REQUEST_BATTERY_OP) {
            // the result code is always 0 even when battery permission were granted
            requestNotificationPermissionIfNeeded();
            XmppConnectionService.toggleForegroundService(xmppConnectionService);
        }
    }

    private void handleNegativeActivityResult(int requestCode) {
        Conversation conversation = ConversationFragment.getConversationReliable(this);
        switch (requestCode) {
            case REQUEST_DECRYPT_PGP:
                if (conversation == null) {
                    break;
                }
                conversation.getAccount().getPgpDecryptionService().giveUpCurrentDecryption();
                break;
            case REQUEST_BATTERY_OP:
                setNeverAskForBatteryOptimizationsAgain();
                break;
        }
    }

    private void handlePositiveActivityResult(int requestCode, final Intent data) {
        Conversation conversation = ConversationFragment.getConversationReliable(this);
        if (conversation == null) {
            Log.d(Config.LOGTAG, "conversation not found");
            return;
        }
        switch (requestCode) {
            case REQUEST_DECRYPT_PGP:
                conversation.getAccount().getPgpDecryptionService().continueDecryption(data);
                break;
            case REQUEST_CHOOSE_PGP_ID:
                long id = data.getLongExtra(OpenPgpApi.EXTRA_SIGN_KEY_ID, 0);
                if (id != 0) {
                    conversation.getAccount().setPgpSignId(id);
                    announcePgp(conversation.getAccount(), null, null, onOpenPGPKeyPublished);
                } else {
                    choosePgpSignId(conversation.getAccount());
                }
                break;
            case REQUEST_ANNOUNCE_PGP:
                announcePgp(conversation.getAccount(), conversation, data, onOpenPGPKeyPublished);
                break;
        }
    }

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // The Back button / predictive-back gesture pop the chat off the back
        // stack via the FragmentManager's own callback, which sits above our
        // OnBackPressedCallbacks and never reaches closeChatFragmentIfOpen(). So
        // we restore the originating row's keyboard highlight here, when the
        // single-pane back stack drains back to the overview.
        getSupportFragmentManager()
                .addOnBackStackChangedListener(
                        () -> {
                            if (getSupportFragmentManager().getBackStackEntryCount() != 0
                                    || lastOpenedConversationUuid == null) {
                                return;
                            }
                            if (binding == null || binding.secondaryFragment != null) {
                                return; // two-pane never pops to an empty back stack
                            }
                            final String uuid = lastOpenedConversationUuid;
                            lastOpenedConversationUuid = null;
                            binding.getRoot()
                                    .post(
                                            () -> {
                                                final var overview = getOverviewFragment();
                                                if (overview != null) {
                                                    overview.focusConversation(uuid);
                                                }
                                            });
                        });
        ConversationMenuConfigurator.reloadFeatures(this);
        OmemoSetting.load(this);
        this.binding = DataBindingUtil.setContentView(this, R.layout.activity_conversations);
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());
        setSupportActionBar(binding.toolbar);
        configureActionBar(getSupportActionBar());
        // Keep hardware-keyboard focus off the toolbar entirely — the title,
        // QR/kebab actions and the search-close button should never be reachable
        // by the arrow keys (only the search field, filter tabs and chat rows
        // are). Touch and TalkBack are unaffected.
        binding.toolbar.setDescendantFocusability(
                android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        // AppBarLayout defaults touchscreenBlocksFocus=true, which makes the
        // framework reject D-pad/keyboard focus on any child that isn't
        // focusableInTouchMode — including the filter TabView. That's why
        // tabView.requestFocus() always returned false and focus stayed stuck
        // on a chat row. Clear it so the filter tabs can take keyboard focus
        // (the toolbar above is already kept off the arrow-key order via its
        // FOCUS_BLOCK_DESCENDANTS just set).
        binding.appBarLayout.setTouchscreenBlocksFocus(false);
        binding.searchBarClear.setFocusable(false);
        // The collapsed search "pill" is clickable+focusable in XML; keep it out
        // of the arrow-key order so only the search field, tabs and chat rows
        // are reachable (tap still works via its click listener).
        binding.searchBar.setFocusable(false);
        // Tab-walk callback — registered FIRST so subsequent callbacks
        // (the search-jump one below) get higher priority. AndroidX's
        // dispatcher iterates registered callbacks in reverse, last
        // added wins when both are enabled.
        this.tabBackCallback = new androidx.activity.OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                // While chats are selected, Back clears the selection first.
                final var overview = getOverviewFragment();
                if (overview != null && overview.exitMultiSelectIfActive()) {
                    return;
                }
                // Back from the overview unwinds in steps, so each press undoes one
                // thing instead of jumping straight out:
                //  1. a row highlight is showing  → dismiss it (keep the row
                //     focused so Up/Down still work);
                //  2. highlight dismissed AND the list isn't already at the top →
                //     snap the list to the top and hand focus to the tab strip;
                //  3. otherwise (already at the top, or tab focused) → fall through
                //     and let Back walk tabs / exit.
                if (isOverviewItemHighlighted()) {
                    if (overview != null && overview.dismissRowHighlight()) {
                        return; // step 1
                    }
                    // Already at the top → nothing to scroll to; let this Back exit
                    // instead of inserting a redundant focus-the-tabs step.
                    if (overview != null && !overview.isListAtTop()) {
                        overview.scrollToTop();
                        if (requestFocusOnSelectedTab()) {
                            return; // step 2
                        }
                    }
                }
                // Pop open chat fragment first (mirrors the toolbar
                // up-arrow's behaviour) so back closes the chat before
                // it starts walking tabs.
                if (closeChatFragmentIfOpen()) {
                    return;
                }
                if (binding == null || binding.filterTabs == null) {
                    finish();
                    return;
                }
                final int current = binding.filterTabs.getSelectedTabPosition();
                for (int prev = current - 1; prev >= 0; prev--) {
                    final com.google.android.material.tabs.TabLayout.Tab tab =
                            binding.filterTabs.getTabAt(prev);
                    if (tab != null
                            && tab.view.getVisibility() != android.view.View.GONE) {
                        binding.filterTabs.selectTab(tab);
                        return;
                    }
                }
                // Already at the leftmost visible tab — exit.
                finish();
            }
        };
        // Registered WITHOUT a lifecycle owner: a lifecycle-tied callback is
        // re-added to the dispatcher on every onStart (after the fragments reach
        // STARTED), which would flip it above the chat fragment's back callbacks
        // after a resume — making Back close the chat instead of first clearing a
        // bubble highlight / emoji picker / reply etc. Adding it once keeps it
        // permanently below the fragment callbacks (which re-add on each resume).
        getOnBackPressedDispatcher().addCallback(this.tabBackCallback);
        // When this activity was opened from a SearchActivity result tap,
        // override the back press to reopen SearchActivity (pre-filled with
        // the same query so the result list is right there). SearchActivity
        // also restores its scroll position via a static field, so the user
        // lands back where they were — same query, same scroll. The
        // callback stays disabled until applyBackToSearchExtra flips it on.
        this.backToSearchCallback = new androidx.activity.OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                final String term = backToSearchTerm;
                final String convUuid = backToSearchConvUuid;
                backToSearchTerm = null;
                backToSearchConvUuid = null;
                setEnabled(false);
                final Intent intent = new Intent(
                        ConversationsActivity.this, SearchActivity.class);
                if (term != null) {
                    intent.putExtra(SearchActivity.EXTRA_SEARCH_TERM, term);
                }
                // Re-scope SearchActivity to the original chat so its
                // session context survives — back from this relaunched
                // search will then route to that chat instead of being
                // demoted to "overview" (the bug that landed users on
                // main when they came from "search this conversation").
                if (convUuid != null) {
                    intent.putExtra(SearchActivity.EXTRA_CONVERSATION_UUID, convUuid);
                }
                startActivity(intent);
            }
        };
        getOnBackPressedDispatcher().addCallback(this, this.backToSearchCallback);
        // Two-pane: a chat stays open beside the overview and its message box keeps
        // keyboard focus, so a physical keyboard's keystrokes get committed into
        // that field (via the IME) instead of reaching the list's type-to-search.
        // While the compose field holds focus, Back releases it to the chat list.
        // Gated to two-pane + compose-focused via the global focus listener below,
        // so single-pane Back (which should leave the chat) is unaffected.
        this.composeFocusBackCallback = new androidx.activity.OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                final android.view.View focused = getCurrentFocus();
                if (focused != null) {
                    focused.clearFocus();
                    final var imm = (android.view.inputmethod.InputMethodManager)
                            getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.hideSoftInputFromWindow(focused.getWindowToken(), 0);
                    }
                }
                // Hand focus to the chat list so the IME stops serving the compose
                // field and the next keystroke opens type-to-search.
                final var overview = getOverviewFragment();
                if (overview != null) {
                    overview.requestListFocus();
                }
            }
        };
        getOnBackPressedDispatcher().addCallback(this, this.composeFocusBackCallback);
        // Keep composeFocusBackCallback enabled while keyboard focus is anywhere
        // inside the two-pane conversation pane (compose box OR message list), so
        // Back hands focus back to the chat list regardless of which chat view the
        // user was on.
        getWindow()
                .getDecorView()
                .getViewTreeObserver()
                .addOnGlobalFocusChangeListener(
                        (oldFocus, newFocus) -> {
                            if (composeFocusBackCallback == null || binding == null) {
                                return;
                            }
                            final boolean inConversation =
                                    binding.secondaryFragment != null
                                            && isConversationSurfaceFocused(newFocus);
                            composeFocusBackCallback.setEnabled(inConversation);
                        });
        // Registered LAST so it's the highest-priority callback while
        // enabled. Stays disabled until the user opens the inline search
        // bar; setSearchBarInputMode() flips the enabled state to track
        // the bar's visibility.
        this.searchCloseCallback = new androidx.activity.OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                setSearchBarInputMode(false);
            }
        };
        getOnBackPressedDispatcher().addCallback(this, this.searchCloseCallback);
        // Capture an extra carried over from the launching intent (the
        // search jump). Has to run after the dispatcher callback is
        // registered, before the rest of the activity wires up.
        applyBackToSearchExtra(getIntent());
        applyShowOverviewExtra(getIntent());
        this.getSupportFragmentManager()
                .addOnBackStackChangedListener(this::invalidateActionBarTitle);
        this.getSupportFragmentManager()
                .addOnBackStackChangedListener(this::showDialogsIfMainIsOverview);
        // Repopulate fragment-instance fields after a back-stack pop (e.g.
        // user backs out of a conversation into the overview). Without
        // this, code paths that read the fields directly stay stale until
        // the user taps a tab; the gesture-detector path uses
        // isOverviewOrStoriesShowing() and is self-healing regardless.
        this.getSupportFragmentManager()
                .addOnBackStackChangedListener(this::rescanFragmentReferences);
        // When a chat is popped and the overview returns, release any IME that is
        // still bound to the now-destroyed compose field (single-pane, esp. when
        // the chat was opened by touch) so physical-keyboard keys reach
        // type-to-search instead of being committed into the dead editor.
        this.getSupportFragmentManager()
                .addOnBackStackChangedListener(this::releaseStaleImeOnOverview);
        this.initializeFragments();
        this.invalidateActionBarTitle();
        // Search bar — expands an inline input for filtering chats/contacts (chat
        // tabs) or stories (story tab). Full-text message search has moved to the
        // kebab menu under "Linked devices".
        binding.searchBar.setOnClickListener(v -> {
            if (binding.searchBarInput.getVisibility() != android.view.View.VISIBLE) {
                setSearchBarInputMode(true);
            }
        });
        // Drop focus from the search input the moment the IME goes away.
        // Without this the EditText keeps focus after the keyboard is
        // dismissed (back press, swipe down, IME action) and the blinking
        // caret stays visible against a keyboard-less screen — the user
        // expects the caret to vanish in lockstep with the keyboard.
        // Subscribed on the EditText (a leaf with no system-bar padding
        // responsibilities) rather than the root view, otherwise it
        // overrides the activity's default insets handling and the status
        // bar starts drawing under the app bar.
        androidx.core.view.ViewCompat.setWindowInsetsAnimationCallback(
                binding.searchBarInput,
                new androidx.core.view.WindowInsetsAnimationCompat.Callback(
                        androidx.core.view.WindowInsetsAnimationCompat.Callback
                                .DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                    @androidx.annotation.NonNull
                    @Override
                    public androidx.core.view.WindowInsetsCompat onProgress(
                            @androidx.annotation.NonNull
                                    androidx.core.view.WindowInsetsCompat insets,
                            @androidx.annotation.NonNull
                                    java.util.List<
                                            androidx.core.view.WindowInsetsAnimationCompat>
                                    runningAnimations) {
                        return insets;
                    }

                    @Override
                    public void onEnd(
                            @androidx.annotation.NonNull
                                    androidx.core.view.WindowInsetsAnimationCompat
                                            animation) {
                        if ((animation.getTypeMask()
                                        & androidx.core.view.WindowInsetsCompat.Type.ime())
                                == 0) {
                            return;
                        }
                        final var rootInsets =
                                androidx.core.view.ViewCompat.getRootWindowInsets(
                                        binding.searchBarInput);
                        if (rootInsets != null
                                && !rootInsets.isVisible(
                                        androidx.core.view.WindowInsetsCompat.Type.ime())
                                && binding.searchBarInput.hasFocus()) {
                            binding.searchBarInput.clearFocus();
                        }
                    }
                });
        binding.searchBarInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                binding.searchBarClear.setVisibility(s.length() > 0
                        ? android.view.View.VISIBLE : android.view.View.GONE);
                // The search bar is closed but text is arriving anyway. On devices
                // where a physical keyboard is routed through the IME, the keyboard
                // stays bound to this EditText (as the IME's served view) even after
                // the bar is closed — so keystrokes are committed straight into the
                // hidden field via commitText, bypassing dispatchKeyEvent entirely.
                // Earlier this silently filtered the chat list to empty with no
                // visible bar (the reported glitch). Rather than fight the IME,
                // treat that committed text as the user typing a search: reveal the
                // bar around whatever is already in the field (no setText, so the
                // committed text is preserved), then fall through to filter.
                if (binding.searchBarContainer.getVisibility()
                        != android.view.View.VISIBLE) {
                    if (s.length() == 0) {
                        // The clear-on-close write; nothing to show.
                        return;
                    }
                    binding.searchBarContainer.setVisibility(android.view.View.VISIBLE);
                    binding.searchBarText.setVisibility(android.view.View.GONE);
                    binding.searchBarInput.setVisibility(android.view.View.VISIBLE);
                    updateSearchBarLabel();
                    if (searchCloseCallback != null) {
                        searchCloseCallback.setEnabled(true);
                    }
                    invalidateOptionsMenu();
                }
                if (isStoryTabActive()) {
                    if (storiesFragment != null && storiesFragment.isAdded()) {
                        storiesFragment.filterStories(s.toString());
                    }
                } else {
                    final var overview = getOverviewFragment();
                    if (overview != null) {
                        overview.setSearchQuery(s.toString());
                    }
                }
            }
            @Override
            public void afterTextChanged(Editable s) {}
        });
        binding.searchBarClear.setOnClickListener(v -> binding.searchBarInput.setText(""));
        // Keep keyboard focus penned between the search field and the chat
        // list: Left/Right out of the field loop back to itself (so arrows
        // can't escape to the clear button), while the EditText still consumes
        // them for caret movement before focus search runs.
        binding.searchBarInput.setNextFocusLeftId(R.id.search_bar_input);
        binding.searchBarInput.setNextFocusRightId(R.id.search_bar_input);
        binding.searchBarInput.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() != KeyEvent.ACTION_DOWN) {
                return false;
            }
            final var overview = getOverviewFragment();
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    // Into the list of whichever tab is showing. Always consumed
                    // so focus can't fall through to the FAB when it's empty.
                    focusForegroundFirstItem();
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    // Nothing above the search field should take focus (the
                    // toolbar title / kebab are off-limits to the keyboard).
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT: {
                    // When the search has no results there are no rows to hop to,
                    // so let Left/Right switch tabs straight from the field
                    // (keeping focus here to keep refining the query). With
                    // results, leave them for caret movement.
                    final boolean empty = overview == null || !overview.hasListItems();
                    if (empty) {
                        moveFilterTab(keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1, false);
                        return true;
                    }
                    return false;
                }
                default:
                    return false;
            }
        });
        // Filter tabs setup
        setupFilterTabs();
        setupTabSwipeGesture();
        // Restore tab position after recreation (theme/color change)
        if (savedInstanceState != null) {
            int restoredTab = savedInstanceState.getInt(STATE_TAB_POSITION, 0);
            // If the restored tab is hidden (e.g. Group tab when filter tabs disabled), fall back to 0
            if (restoredTab >= 0 && restoredTab < binding.filterTabs.getTabCount()) {
                final var tab = binding.filterTabs.getTabAt(restoredTab);
                if (tab != null && tab.view.getVisibility() == android.view.View.VISIBLE) {
                    tab.select();
                } else {
                    final var fallback = binding.filterTabs.getTabAt(0);
                    if (fallback != null) fallback.select();
                }
            }
        }
        final Intent intent;
        if (savedInstanceState == null) {
            intent = getIntent();
        } else {
            intent = savedInstanceState.getParcelable("intent");
        }
        if (isViewOrShareIntent(intent)) {
            pendingViewIntent.push(intent);
            setIntent(createLauncherIntent(this));
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.activity_conversations, menu);
        final var qrCodeActions = menu.findItem(R.id.action_qr_codes);
        if (qrCodeActions == null) {
            return super.onCreateOptionsMenu(menu);
        }
        // Overview + Stories are both add()ed to R.id.main_fragment with
        // one hidden, so findFragmentById returns whichever was added
        // last (Stories) regardless of which is visible. Walk the manager
        // and pick the actually-visible fragment instead.
        Fragment fragment = null;
        for (final var f : getSupportFragmentManager().getFragments()) {
            if (f.isAdded() && !f.isHidden() && f.getId() == R.id.main_fragment) {
                fragment = f;
                break;
            }
        }
        // "Mark all as read" is an overview-screen action — it operates
        // across every conversation at once. The fragment menu inside a
        // chat is merged with the activity menu, which used to leak this
        // item into the per-chat kebab; gate it on actually being on the
        // chat list. Stories/other fragments don't expose a per-chat
        // unread state either, so they don't show it.
        final var markAllRead = menu.findItem(R.id.action_mark_all_read);
        if (markAllRead != null) {
            markAllRead.setVisible(fragment instanceof ConversationsOverviewFragment);
        }
        // Toolbar magnifier: shown on the chat list and stories tab,
        // icon flips to a close X while the inline search bar is open.
        final var searchFilter = menu.findItem(R.id.action_search_filter);
        if (searchFilter != null) {
            final boolean overviewOrStories =
                    fragment instanceof ConversationsOverviewFragment
                            || fragment instanceof StoriesFragment;
            searchFilter.setVisible(overviewOrStories);
            final boolean searchOpen =
                    binding.searchBarContainer.getVisibility() == android.view.View.VISIBLE;
            searchFilter.setIcon(searchOpen
                    ? R.drawable.ic_close_24dp
                    : R.drawable.ic_search_24dp);
            searchFilter.setTitle(searchOpen ? R.string.close : R.string.search_chat);
        }
        boolean visible =
                getResources().getBoolean(R.bool.show_qr_code_scan)
                        && (fragment instanceof ConversationsOverviewFragment
                            || fragment instanceof StoriesFragment);
        if (visible) {
            final var qrCodeScanMenuItem = menu.findItem(R.id.action_scan_qr_code);
            final var showQrCodeMenuItem = menu.findItem(R.id.action_show_qr_code);
            final var easyOnboardInvite = menu.findItem(R.id.action_easy_invite);
            qrCodeActions.setVisible(true);
            qrCodeScanMenuItem.setVisible(isCameraFeatureAvailable());
            showQrCodeMenuItem.setVisible(new AccountPickerDialog.Enabled(this).hasAnyAccounts());
            easyOnboardInvite.setVisible(new AccountPickerDialog.EasyInvite(this).hasAnyAccounts());
        } else {
            qrCodeActions.setVisible(false);
        }
        return super.onCreateOptionsMenu(menu);
    }

    @Override
    public void onConversationSelected(Conversation conversation) {
        clearPendingViewIntent();
        if (ConversationFragment.getConversation(this) == conversation) {
            Log.d(
                    Config.LOGTAG,
                    "ignore onConversationSelected() because conversation is already open");
            return;
        }
        openConversation(conversation, null);
    }

    public void clearPendingViewIntent() {
        if (pendingViewIntent.clear()) {
            Log.e(Config.LOGTAG, "cleared pending view intent");
        }
    }

    private void openConversation(@Nullable final Conversation conversation, final Bundle extras) {
        // Reset the search bar before navigating into a chat — when the user
        // comes back the overview should be a fresh slate, not still showing
        // the filtered result list from the previous query.
        if (conversation != null) {
            clearSearch();
        }
        final var fragmentManager = getSupportFragmentManager();
        executePendingTransactions(fragmentManager);
        final boolean mainNeedsRefresh;
        if (binding.secondaryFragment != null) {
            fragmentManager.popBackStackImmediate();
            final var secondaryFragment = fragmentManager.findFragmentById(R.id.secondary_fragment);
            if (conversation == null) {
                if (secondaryFragment != null) {
                    Log.d(Config.LOGTAG, "not loading conversation. removing secondary");
                    final var transaction = fragmentManager.beginTransaction();
                    transaction.remove(secondaryFragment);
                    transaction.runOnCommit(this::invalidateActionBarTitle);
                    transaction.commitAllowingStateLoss();
                } else {
                    Log.d(Config.LOGTAG, "not loading conversation and secondary is already empty");
                }
            } else {
                final ConversationFragment conversationFragment;
                if (secondaryFragment instanceof ConversationFragment cf) {
                    conversationFragment = cf;
                    cf.reInit(conversation, extras == null ? new Bundle() : extras);
                } else {
                    final var cf = new ConversationFragment();
                    FragmentTransaction fragmentTransaction = fragmentManager.beginTransaction();
                    fragmentTransaction.replace(R.id.secondary_fragment, cf);
                    fragmentTransaction.runOnCommit(
                            () -> {
                                invalidateActionBarTitle();
                                refreshFragment(R.id.main_fragment);
                            });
                    fragmentTransaction.commitAllowingStateLoss();
                    conversationFragment = cf;
                }
                conversationFragment.reInit(conversation, extras == null ? new Bundle() : extras);
            }
            mainNeedsRefresh = true;
        } else if (conversation != null) {
            mainNeedsRefresh = false;
            // Single-pane: remember which row we left from so the back-stack
            // listener can re-highlight it when the chat is popped.
            lastOpenedConversationUuid = conversation.getUuid();
            final Fragment mainFragment = fragmentManager.findFragmentById(R.id.main_fragment);
            final ConversationFragment conversationFragment;
            if (mainFragment instanceof ConversationFragment cf) {
                conversationFragment = cf;
            } else {
                conversationFragment = new ConversationFragment();
                FragmentTransaction fragmentTransaction = fragmentManager.beginTransaction();
                fragmentTransaction.replace(R.id.main_fragment, conversationFragment);
                fragmentTransaction.addToBackStack(null);
                fragmentTransaction.commitAllowingStateLoss();
            }
            conversationFragment.reInit(conversation, extras == null ? new Bundle() : extras);
        } else {
            mainNeedsRefresh = false;
        }
        if (mainNeedsRefresh) {
            refreshFragment(R.id.main_fragment);
        }
        invalidateActionBarTitle();
    }

    private void openConversationOrCatch(
            @Nullable final Conversation conversation, final Bundle extras) {
        try {
            openConversation(conversation, extras);
        } catch (final IllegalStateException e) {
            Log.d(Config.LOGTAG, "could not open conversation", e);
        }
    }

    private static void executePendingTransactions(final FragmentManager fragmentManager) {
        try {
            fragmentManager.executePendingTransactions();
        } catch (final Exception e) {
            Log.e(Config.LOGTAG, "unable to execute pending fragment transactions");
        }
    }

    public boolean onXmppUriClicked(final MiniUri.Xmpp uri) {
        if (uri.isAddress() && uri.getOmemoFingerprints().isEmpty()) {
            final Conversation conversation =
                    xmppConnectionService.findUniqueConversationByJid(uri);
            if (conversation != null) {
                openConversation(conversation, null);
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean onOptionsItemSelected(final MenuItem item) {
        if (MenuDoubleTabUtil.shouldIgnoreTap()) {
            return false;
        }
        final int itemId = item.getItemId();
        if (itemId == android.R.id.home) {
            // Toolbar up-arrow should mirror the system back press —
            // search-jump returns to SearchActivity, otherwise the
            // chat fragment is popped to reveal the overview. We
            // route through the same callbacks the back gesture uses
            // so session-clearing on chat close is honoured identically.
            if (backToSearchCallback != null && backToSearchCallback.isEnabled()) {
                backToSearchCallback.handleOnBackPressed();
                return true;
            }
            if (closeChatFragmentIfOpen()) {
                return true;
            }
        } else if (itemId == R.id.action_scan_qr_code) {
            requestPermissionAndScanQrCode();
            return true;
        } else if (itemId == R.id.action_show_qr_code) {
            new AccountPickerDialog.Enabled(this).pick(a -> showQrCode(a.getShareableUri()));
            return true;
        } else if (itemId == R.id.action_search_all_conversations) {
            // Remember where the user was — open chat or overview — so
            // back from SearchActivity returns to that exact state
            // rather than to the chat the search jump landed on.
            final Conversation openConv = ConversationFragment.getConversation(this);
            SearchActivity.setNextOriginConversationUuid(
                    openConv == null ? null : openConv.getUuid());
            startActivity(new Intent(this, SearchActivity.class));
            return true;
        } else if (itemId == R.id.action_search_this_conversation) {
            final Conversation conversation = ConversationFragment.getConversation(this);
            if (conversation == null) {
                return true;
            }
            // The chat that hosts "search this conversation" is also
            // the origin to return to on back.
            SearchActivity.setNextOriginConversationUuid(conversation.getUuid());
            final Intent intent = new Intent(this, SearchActivity.class);
            intent.putExtra(SearchActivity.EXTRA_CONVERSATION_UUID, conversation.getUuid());
            startActivity(intent);
            return true;
        } else if (itemId == R.id.action_web_companion) {
            startActivity(new Intent(this, CompanionActivity.class));
            return true;
        } else if (itemId == R.id.action_mark_all_read) {
            confirmMarkAllConversationsRead();
            return true;
        } else if (itemId == R.id.action_search_filter) {
            final boolean searchOpen =
                    binding.searchBarContainer.getVisibility() == android.view.View.VISIBLE;
            setSearchBarInputMode(!searchOpen);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void confirmMarkAllConversationsRead() {
        // Skip the confirmation dialog entirely when nothing is unread —
        // tapping "Mark all as read" with no unreads should be a silent
        // no-op, not a useless prompt.
        if (xmppConnectionService == null) return;
        boolean anyUnread = false;
        for (final Conversation conversation : xmppConnectionService.getConversations()) {
            if (conversation.unreadCount() > 0) {
                anyUnread = true;
                break;
            }
        }
        if (!anyUnread) return;
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.mark_all_as_read)
                .setMessage(R.string.mark_all_as_read_confirm)
                .setPositiveButton(R.string.confirm, (d, w) -> markAllConversationsRead())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void markAllConversationsRead() {
        if (xmppConnectionService == null) {
            return;
        }
        for (final Conversation conversation : xmppConnectionService.getConversations()) {
            // sendReadMarker = markRead + dispatch DisplayedManager so the
            // sender sees the read receipt. Empty-list short-circuits inside
            // sendReadMarker, so this is cheap for already-read chats.
            xmppConnectionService.sendReadMarker(conversation, null);
        }
        xmppConnectionService.updateUnreadCountBadge();
    }

    @Override
    public boolean onKeyDown(final int keyCode, final KeyEvent keyEvent) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP && keyEvent.isCtrlPressed()) {
            final ConversationFragment conversationFragment = ConversationFragment.get(this);
            if (conversationFragment != null && conversationFragment.onArrowUpCtrlPressed()) {
                return true;
            }
        }
        // Hardware-keyboard navigation on the chats / stories overview:
        // Left/Right move between filter tabs, Up from the first chat row hops
        // back to the search bar, Down on the last chat row stays put (so focus
        // doesn't spill onto the FAB). (Printing keys / backspace are handled
        // earlier in dispatchKeyEvent so they work even when a tab — which can
        // swallow letter keys — holds focus.)
        if (handleOverviewKeyNavigation(keyCode, keyEvent)) {
            return true;
        }
        return super.onKeyDown(keyCode, keyEvent);
    }

    @Override
    public boolean dispatchKeyEvent(final KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && !mActivityPaused && hasWindowFocus()
                && isChatsOverviewForeground()) {
            final int kc = event.getKeyCode();
            final var overview = getOverviewFragment();
            if (overview != null && overview.isMultiSelectActive()) {
                // While selecting: Up/Down walk the rows; Left/Right do nothing
                // (no tab swipe); the selection shortcuts (p/n/x/h/s/…) run and
                // every other key is consumed so nothing opens the search bar or
                // lets focus escape to the toolbar.
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_UP) {
                    overview.moveSelectionFocus(-1);
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                    overview.moveSelectionFocus(1);
                    return true;
                }
                overview.handleSelectionShortcut(kc);
                return true;
            } else if (overview != null
                    && (kc == KeyEvent.KEYCODE_SPACE
                            || kc == KeyEvent.KEYCODE_ENTER || kc == KeyEvent.KEYCODE_NUMPAD_ENTER
                            || kc == KeyEvent.KEYCODE_DPAD_CENTER)
                    && overview.handleSelectionKey(kc)) {
                // Space/Enter/center start selecting the focused row. 's' is NOT
                // here on purpose: with nothing selected it must type into the
                // search like any other character; it only toggles selection
                // once multi-select is already active (handled above).
                return true;
            }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && handleOverviewSearchTyping(event)) {
            return true;
        }
        // Type-to-compose inside an open chat: a printing key with the compose
        // field unfocused focuses it and seeds the character. Only while this
        // window is foreground/focused.
        if (event.getAction() == KeyEvent.ACTION_DOWN && !mActivityPaused && hasWindowFocus()) {
            final var conversationFragment = ConversationFragment.get(this);
            if (conversationFragment != null) {
                // Voice-note shortcuts first (record / pause / cancel / send /
                // speed) so e.g. 'p' during recording isn't typed into compose.
                if (conversationFragment.handleVoiceShortcut(event)) {
                    return true;
                }
                // 'k' opens the conversation kebab while navigating with the
                // keyboard (not while typing) — before type-to-compose so it
                // isn't seeded into the compose field.
                if (conversationFragment.handleKebabShortcut(event)) {
                    return true;
                }
                // After a touch swipe the message list loses D-pad focus; if a
                // bubble is still highlighted, re-focus the list so the arrow /
                // shortcut key reaches it (side-effect only; doesn't consume).
                conversationFragment.refocusMessageListIfNavActive(event);
                if (conversationFragment.focusComposeWithTypedKey(event)) {
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /**
     * Routes typing on the overview to the search field, regardless of whether a
     * tab or a chat row currently holds focus:
     *   - a printing key with the search closed opens it seeded with that char;
     *   - a printing key with the search already open returns focus to the field
     *     and appends the char;
     *   - Backspace with the search open returns to the field and deletes a char.
     * Intercepted in dispatchKeyEvent (before the focused view) so it isn't
     * swallowed by a focused tab. Returns true when consumed.
     */
    private boolean handleOverviewSearchTyping(final KeyEvent event) {
        if (binding == null
                || binding.searchBarInput == null
                || binding.searchBarContainer == null) {
            return false;
        }
        // type-to-search is a keyboard shortcut; off → typing doesn't open search.
        if (!new AppSettings(this).isKeyboardShortcuts()) {
            return false;
        }
        // Only seed the search field while this activity is actually in the
        // foreground AND holds input focus. Without this, key events arriving
        // while another activity is on top (e.g. the full-screen
        // StoryViewerActivity) would still be routed into the now-hidden
        // overview search bar instead of the screen the user is looking at.
        if (mActivityPaused || !hasWindowFocus()) {
            return false;
        }
        if (event.isCtrlPressed() || event.isAltPressed() || event.isMetaPressed()) {
            return false;
        }
        // Overview surface only (the shared search bar applies there).
        if (!isOverviewSearchSurface()) {
            return false;
        }
        final boolean searchOpen =
                binding.searchBarInput.getVisibility() == android.view.View.VISIBLE;
        final boolean fieldFocused = getCurrentFocus() == binding.searchBarInput;
        final int keyCode = event.getKeyCode();
        if (keyCode == KeyEvent.KEYCODE_DEL) {
            if (!searchOpen) {
                return false;
            }
            final var text = binding.searchBarInput.getText();
            final int len = text == null ? 0 : text.length();
            if (len == 0) {
                // Search bar already empty → backspace closes it (works whether
                // or not the field currently holds focus).
                setSearchBarInputMode(false);
                return true;
            }
            if (fieldFocused) {
                return false; // let the EditText delete the last char natively
            }
            focusSearchFieldAtEnd();
            text.delete(len - 1, len);
            return true;
        }
        // For other keys, when the field itself has focus let normal editing run.
        if (fieldFocused) {
            return false;
        }
        if (keyCode == KeyEvent.KEYCODE_SPACE || !event.isPrintingKey()) {
            return false;
        }
        final int unicodeChar = event.getUnicodeChar();
        if (unicodeChar == 0
                || (unicodeChar & android.view.KeyCharacterMap.COMBINING_ACCENT) != 0) {
            return false;
        }
        final String typed = String.valueOf((char) unicodeChar);
        if (searchOpen) {
            focusSearchFieldAtEnd();
            binding.searchBarInput.append(typed);
        } else {
            setSearchBarInputMode(true);
            binding.searchBarInput.setText(typed);
            binding.searchBarInput.setSelection(binding.searchBarInput.getText().length());
        }
        return true;
    }

    /**
     * Whether typed characters should route to the overview search bar right now.
     * Narrow layout: the filter tabs exist and their visibility tracks whether the
     * overview (not a full-screen chat) is foreground. Wide two-pane layout: there
     * are no filter tabs and the overview is always shown beside the chat, so only
     * treat typing as search when the search bar is already open or the overview
     * list holds keyboard focus — never while the conversation's compose box or
     * message list is focused (that typing belongs to the chat).
     */
    private boolean isOverviewSearchSurface() {
        if (binding == null || binding.searchBarContainer == null) {
            return false;
        }
        if (binding.filterTabs != null) {
            return binding.filterTabs.getVisibility() == android.view.View.VISIBLE;
        }
        if (binding.searchBarInput.getVisibility() == android.view.View.VISIBLE) {
            return true;
        }
        // Wide layout: search is the typing target unless the chat pane actually
        // holds keyboard focus. Requiring the overview list to hold focus failed
        // for touch-opened chats (touch mode → no chat view ever takes keyboard
        // focus, so the list never gained it on Back either).
        return !isConversationSurfaceFocused(getCurrentFocus());
    }

    /** Whether the given (focused) view lives inside the open conversation
     *  fragment — i.e. the user is interacting with the chat pane, not the
     *  overview. Used in two-pane to decide whether Back should hand focus back to
     *  the chat list. */
    private boolean isConversationSurfaceFocused(final android.view.View focused) {
        if (focused == null) {
            return false;
        }
        final var cf = ConversationFragment.get(this);
        final android.view.View root = cf == null ? null : cf.getView();
        if (root == null) {
            return false;
        }
        android.view.View v = focused;
        while (v != null) {
            if (v == root) {
                return true;
            }
            final android.view.ViewParent p = v.getParent();
            if (!(p instanceof android.view.View)) {
                break;
            }
            v = (android.view.View) p;
        }
        return false;
    }

    private void focusSearchFieldAtEnd() {
        binding.searchBarInput.requestFocus();
        final var text = binding.searchBarInput.getText();
        binding.searchBarInput.setSelection(text == null ? 0 : text.length());
    }

    /**
     * Hardware-keyboard navigation across the chats / stories overview:
     *   - Left / Right move the selection between filter tabs (skipping any
     *     hidden tab, e.g. Group when the filter-tabs setting is off), and
     *     work from either tab so the user can always get back from Stories.
     *   - Up, while on the first chat row and the search bar is open, returns
     *     focus to the search field; otherwise it falls through to the default
     *     row-to-row movement.
     *   - Down on the last chat row is swallowed so focus stays in the list
     *     instead of jumping onto the FAB.
     * Returns true only when the key was consumed.
     */
    /**
     * Play the framework D-pad navigation "tick" for a focus move that our own key
     * handler performed (and consumed), so the framework never got to play it.
     * Gated by the navigation-sound master switch — when off, our handlers stay
     * silent (the whole point); when on, this restores the tick the framework
     * would have made. {@code focusDirection} is a {@code View.FOCUS_*}.
     */
    private boolean handleOverviewKeyNavigation(final int keyCode, final KeyEvent keyEvent) {
        if (binding == null) {
            return false;
        }
        // Only the foreground, input-focused window should act on the arrow
        // keys. Without this, key events arriving while another activity is on
        // top (e.g. the full-screen StoryViewerActivity) would still drive the
        // tab/list navigation under it — letting the user move around, and even
        // open things, in this activity while a story is playing.
        if (mActivityPaused || !hasWindowFocus()) {
            return false;
        }
        if (keyEvent.isCtrlPressed() || keyEvent.isAltPressed() || keyEvent.isMetaPressed()) {
            return false;
        }
        if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT
                && keyCode != KeyEvent.KEYCODE_DPAD_UP && keyCode != KeyEvent.KEYCODE_DPAD_DOWN) {
            return false;
        }
        final boolean chats = isChatsOverviewForeground();
        final boolean stories = !chats && isStoriesForeground();
        if (!chats && !stories) {
            return false;
        }
        final android.view.View focused = getCurrentFocus();
        // Never hijack the arrow keys while the search field is being edited —
        // there they move the caret.
        if (focused instanceof EditText) {
            return false;
        }
        final boolean onTab = isFilterTabFocused(focused);
        final var overview = chats ? getOverviewFragment() : null;
        final boolean onItem = overview != null && overview.isListItemFocused(focused);
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return moveFilterTab(-1, true);
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return moveFilterTab(1, true);
            case KeyEvent.KEYCODE_DPAD_UP: {
                if (onTab) {
                    // From the tab strip, Up returns to the search bar when it's
                    // open; otherwise stay put (don't escape to the toolbar).
                    focusSearchBarIfOpen();
                    return true;
                }
                if (stories) {
                    // Move focus ourselves (the navigation tick is played centrally
                    // in XmppActivity when this focus move lands), just like the
                    // chat list below. At the very top, hop to the search bar if
                    // it's open instead of letting focus jump to the tabs.
                    if (storiesFragment == null || !storiesFragment.isAdded()
                            || !storiesFragment.containsView(focused)) {
                        return false;
                    }
                    if (storiesFragment.isFirstItemFocused(focused)) {
                        if (!focusSearchBarIfOpen()) {
                            requestFocusOnSelectedTab();
                        }
                        return true;
                    }
                    return storiesFragment.moveFocus(focused, android.view.View.FOCUS_UP);
                }
                if (!onItem) {
                    return false;
                }
                if (overview.isFirstListItemFocused(focused)) {
                    // Top of the list: hop back to the search bar if it's open,
                    // otherwise to the filter tabs.
                    if (!focusSearchBarIfOpen()) {
                        requestFocusOnSelectedTab();
                    }
                    return true;
                }
                // Move focus ourselves so the framework doesn't play its (ungated)
                // D-pad sound; XmppActivity plays the gated tick when focus lands.
                overview.focusAdjacentItem(focused, -1);
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_DOWN: {
                if (onTab) {
                    // Down from the tab strip drops into the list.
                    focusForegroundFirstItem();
                    return true;
                }
                if (stories) {
                    // Move focus ourselves so the framework's (ungated) D-pad
                    // "tick" never plays; moveFocus consumes the key at the bottom
                    // edge too, so focus stays put instead of spilling onto the FAB.
                    if (storiesFragment == null || !storiesFragment.isAdded()
                            || !storiesFragment.containsView(focused)) {
                        return false;
                    }
                    return storiesFragment.moveFocus(focused, android.view.View.FOCUS_DOWN);
                }
                if (!onItem) {
                    return false;
                }
                // Last row: stay put so focus doesn't spill onto the FAB.
                if (overview.isLastListItemFocused(focused)) {
                    return true;
                }
                overview.focusAdjacentItem(focused, 1);
                return true;
            }
            default:
                return false;
        }
    }

    private boolean focusSearchBarIfOpen() {
        if (binding == null
                || binding.searchBarInput.getVisibility() != android.view.View.VISIBLE) {
            return false;
        }
        binding.searchBarInput.requestFocus();
        final var text = binding.searchBarInput.getText();
        binding.searchBarInput.setSelection(text == null ? 0 : text.length());
        return true;
    }

    /** True when keyboard focus is currently on the filter-tab strip. */
    private boolean isFilterTabFocused(final android.view.View v) {
        if (v == null || binding == null || binding.filterTabs == null) {
            return false;
        }
        android.view.ViewParent p = v.getParent();
        while (p != null) {
            if (p == binding.filterTabs) {
                return true;
            }
            p = p.getParent();
        }
        return false;
    }

    /**
     * Move the filter-tab selection by {@code delta}, skipping hidden tabs.
     * Always consumes the key when the tabs are showing so focus can't slip
     * sideways out of the list.
     *
     * @param focusSelectedTab when true, keyboard focus is placed on the now-
     *     selected tab in the strip (so the user stays "on the tab switcher" and
     *     can press Down to enter the list); when false, focus is left where it
     *     is (used when switching tabs straight from the search field so the
     *     user can keep refining the query).
     */
    private boolean moveFilterTab(final int delta, final boolean focusSelectedTab) {
        if (binding == null || binding.filterTabs == null
                || binding.filterTabs.getVisibility() != android.view.View.VISIBLE) {
            return false;
        }
        // Ignore the press while the previous switch is still animating, so a
        // fast double-press can't skip a tab. Consume it either way so focus
        // stays put.
        if (keyboardTabSwitchInProgress) {
            return true;
        }
        final int count = binding.filterTabs.getTabCount();
        int next = binding.filterTabs.getSelectedTabPosition() + delta;
        while (next >= 0 && next < count) {
            final var candidate = binding.filterTabs.getTabAt(next);
            if (candidate != null && candidate.view != null
                    && candidate.view.getVisibility() == android.view.View.VISIBLE) {
                keyboardTabSwitchInProgress = true;
                binding.filterTabs.postDelayed(
                        () -> keyboardTabSwitchInProgress = false, TAB_SWITCH_LOCK_MS);
                if (focusSelectedTab) {
                    // Focus the tab strip BEFORE select() kicks off the list
                    // rebind/animation. Doing it synchronously (not via post())
                    // means the tab already holds focus when the rebind runs, so
                    // the framework never auto-focuses the first row instead.
                    final android.view.View tabView = candidate.view;
                    tabView.setFocusable(true);
                    tabView.requestFocus();
                }
                candidate.select();
                return true;
            }
            next += delta;
        }
        // No visible tab that way — still consume so focus stays put.
        return true;
    }

    /**
     * Keep keyboard focus pinned on the selected filter tab after a tab swap.
     *
     * <p>Left/Right already focus the tab synchronously in {@link
     * #moveFilterTab}, but the Stories/overview swap finishes later (on the
     * slide animation's end) by show()ing a fragment that rebuilds its list.
     * As that fragment's view appears, focus can drift onto its first focusable
     * child (e.g. the "My Story" row), so Enter would open that instead of
     * doing nothing. Re-assert focus on the tab once the swap has settled so the
     * user stays "on the tab switcher"; entering the list still requires Down.
     *
     * <p>No-op in touch mode (touch users don't want a focus ring) and when the
     * search field holds focus (switching tabs straight from the search box
     * keeps focus there so the query can be refined — even with results shown).
     */
    private void pinFocusToSelectedTab() {
        if (binding == null || binding.filterTabs == null
                || binding.filterTabs.isInTouchMode()) {
            return;
        }
        if (getCurrentFocus() instanceof EditText) {
            return;
        }
        binding.filterTabs.post(() -> {
            if (binding == null || binding.filterTabs == null
                    || binding.filterTabs.isInTouchMode()) {
                return;
            }
            final android.view.View focused = getCurrentFocus();
            if (focused instanceof EditText || isFilterTabFocused(focused)) {
                return;
            }
            requestFocusOnSelectedTab();
        });
    }

    /**
     * Move keyboard focus onto the currently selected filter tab. Returns true
     * when focus actually landed there. Shared by the tab-swap pin and the back
     * button's "first back returns to the tabs" step.
     */
    private boolean requestFocusOnSelectedTab() {
        if (binding == null || binding.filterTabs == null) {
            return false;
        }
        final int pos = Math.max(0, binding.filterTabs.getSelectedTabPosition());
        final var tab = binding.filterTabs.getTabAt(pos);
        if (tab != null && tab.view != null) {
            tab.view.setFocusable(true);
            return tab.view.requestFocus();
        }
        return false;
    }

    /**
     * True when a list/content item in the overview or stories tab currently
     * holds keyboard focus (i.e. "something is highlighted") — as opposed to the
     * filter-tab strip, the search field, or nothing. Used so the first Back
     * press returns focus to the tabs before Back resumes its normal job.
     */
    private boolean isOverviewItemHighlighted() {
        if (binding == null || binding.filterTabs == null
                || binding.filterTabs.isInTouchMode()) {
            return false;
        }
        if (!isChatsOverviewForeground() && !isStoriesForeground()) {
            return false;
        }
        final android.view.View focused = getCurrentFocus();
        if (focused == null || focused instanceof EditText) {
            return false;
        }
        return !isFilterTabFocused(focused);
    }

    /** Put keyboard focus on the first row of whichever overview tab is shown. */
    private void focusForegroundFirstItem() {
        if (isChatsOverviewForeground()) {
            final var overview = getOverviewFragment();
            if (overview != null) {
                // Resume from the first visible row, not the top of the list, so
                // arrow-Down into the list lands where the user is looking.
                overview.focusFirstVisibleItem();
            }
        } else if (isStoriesForeground()) {
            if (storiesFragment != null && storiesFragment.isAdded()) {
                storiesFragment.focusFirstItem();
            }
        }
    }

    /** True when the Stories fragment is the visible main fragment. */
    private boolean isStoriesForeground() {
        // Field-based check, matching the rest of this activity (e.g. the
        // backend-connected refresh path). The fragment-walk variant could
        // miss it in some states, which left type-to-search dead on the
        // Stories tab when it had no stories.
        return storiesFragment != null
                && storiesFragment.isAdded()
                && !storiesFragment.isHidden();
    }

    /**
     * True when the conversation-list overview is the visible main fragment.
     * Overview and Stories share R.id.main_fragment with one hidden, so this
     * walks the manager rather than trusting findFragmentById.
     */
    private boolean isChatsOverviewForeground() {
        for (final var f : getSupportFragmentManager().getFragments()) {
            if (f.isAdded() && !f.isHidden() && f.getId() == R.id.main_fragment
                    && f instanceof ConversationsOverviewFragment) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void onWindowFocusChanged(final boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus || this.savedSoftInputState == null) {
            return;
        }
        // The window has focus now, so the forced STATE_VISIBLE has already
        // triggered the IME for the chat. Restore the original state bits so the
        // override doesn't persist to later navigations. Posted so the reset can't
        // pre-empt the show the system is performing for this same focus gain.
        final int restore = this.savedSoftInputState;
        this.savedSoftInputState = null;
        final android.view.Window window = getWindow();
        window.getDecorView()
                .post(
                        () -> {
                            final int mode = window.getAttributes().softInputMode;
                            window.setSoftInputMode(
                                    (mode
                                                    & ~android.view.WindowManager.LayoutParams
                                                            .SOFT_INPUT_MASK_STATE)
                                            | restore);
                        });
    }

    @Override
    public void onSaveInstanceState(@NonNull final Bundle savedInstanceState) {
        final Intent pendingIntent = pendingViewIntent.peek();
        savedInstanceState.putParcelable(
                "intent", pendingIntent != null ? pendingIntent : getIntent());
        savedInstanceState.putInt(STATE_TAB_POSITION, previousTabPosition);
        super.onSaveInstanceState(savedInstanceState);
    }

    @Override
    protected void onNewIntent(@NonNull final Intent intent) {
        super.onNewIntent(intent);
        // Capture the back-to-search marker before processViewIntent +
        // setIntent below replace the live intent with a fresh launcher
        // intent, otherwise the extra is dropped on the floor.
        applyBackToSearchExtra(intent);
        applyShowOverviewExtra(intent);
        if (isViewOrShareIntent(intent)) {
            if (xmppConnectionService != null) {
                clearPendingViewIntent();
                processViewIntent(intent);
            } else {
                pendingViewIntent.push(intent);
            }
        }
        setIntent(createLauncherIntent(this));
    }

    /**
     * Close the currently-open chat fragment (if any), clearing the
     * search session when the chat being closed matches its origin
     * context. Shared between the back-press callback and the toolbar
     * up-arrow so both routes behave identically.
     *
     * @return true when a fragment was popped, false when there was
     *         nothing to close.
     */
    private boolean closeChatFragmentIfOpen() {
        final androidx.fragment.app.FragmentManager fm = getSupportFragmentManager();
        if (fm.getBackStackEntryCount() == 0) return false;
        // Returning to the overview always wipes the search session —
        // a chat is being closed and the user expects the next opening
        // of SearchActivity (from anywhere) to be a clean slate.
        clearSearchSession();
        // Remember which chat we're leaving so we can re-select its row in the
        // overview (more useful than landing on the tabs or the first row).
        final ConversationFragment open = ConversationFragment.get(this);
        final String leavingUuid = open != null && open.getConversation() != null
                ? open.getConversation().getUuid() : null;
        try { fm.popBackStack(); }
        catch (IllegalStateException ignored) {}
        // Once the overview is back, put keyboard focus on the row of the chat
        // we just left (overrides the framework's auto-focus of the first row).
        if (binding != null && binding.getRoot() != null) {
            binding.getRoot().post(() -> {
                final var overview = getOverviewFragment();
                final boolean focused = overview != null && leavingUuid != null
                        && overview.focusConversation(leavingUuid);
                if (focused) {
                    return;
                }
                pinFocusToSelectedTab();
            });
        }
        return true;
    }

    /**
     * Wipe the search session state and disable the back-to-search
     * callback together. Whenever the user crosses a boundary that
     * invalidates the search context (closing the origin chat, opening
     * a different chat from a notification, programmatic show-overview)
     * the callback must come down with the session — otherwise back
     * still routes through SearchActivity even though there's nothing
     * meaningful left to return to.
     */
    void clearSearchSession() {
        SearchActivity.clearSession();
        backToSearchTerm = null;
        backToSearchConvUuid = null;
        if (backToSearchCallback != null) {
            backToSearchCallback.setEnabled(false);
        }
    }

    /**
     * Drop any chat fragment(s) off the back stack to reveal the
     * overview. Triggered by SearchActivity.navigateBackToOrigin when
     * the search session was opened from the chat list — back from
     * SearchActivity needs to actually clear the highlighted chat the
     * jump produced, otherwise the user lands on the chat instead of
     * the overview they expected.
     */
    private void applyShowOverviewExtra(final Intent intent) {
        if (intent == null) return;
        if (!intent.getBooleanExtra(EXTRA_SHOW_OVERVIEW, false)) return;
        // Same rule as closeChatFragmentIfOpen: any time we land back
        // on the overview, the search session is dropped so the next
        // SearchActivity opening is fresh.
        clearSearchSession();
        final androidx.fragment.app.FragmentManager fm = getSupportFragmentManager();
        try {
            while (fm.getBackStackEntryCount() > 0) {
                if (!fm.popBackStackImmediate()) break;
            }
        } catch (final IllegalStateException ignored) {}
    }

    private void applyBackToSearchExtra(final Intent intent) {
        if (intent == null || backToSearchCallback == null) return;
        final String term = intent.getStringExtra(EXTRA_BACK_TO_SEARCH_TERM);
        if (term != null && !term.isEmpty()) {
            this.backToSearchTerm = term;
            // Capture (possibly null) conversation scope alongside the
            // term so the back-to-search relaunch can hand SearchActivity
            // its original this.uuid. Without this the relaunch becomes
            // a "fresh overview search" and the chat-scoped session is
            // lost — back from there then routes to overview instead of
            // the origin chat.
            this.backToSearchConvUuid =
                    intent.getStringExtra(EXTRA_BACK_TO_SEARCH_CONV);
            this.backToSearchCallback.setEnabled(true);
        }
    }

    @Override
    public void onPause() {
        this.mActivityPaused = true;
        super.onPause();
    }

    @Override
    public void onResume() {
        super.onResume();
        this.mActivityPaused = false;
    }

    private void initializeFragments() {
        final var fragmentManager = getSupportFragmentManager();
        final var fragments = fragmentManager.getFragments();
        final var optional = Iterables.tryFind(fragments, f -> f instanceof ConversationFragment);

        // Recover references to restored fragments after config change
        for (final var f : fragments) {
            if (f instanceof ConversationsOverviewFragment cof) {
                overviewFragmentInstance = cof;
            } else if (f instanceof StoriesFragment sf) {
                storiesFragment = sf;
            }
        }

        final var existing = fragmentManager.findFragmentById(R.id.main_fragment);
        if (existing instanceof ConversationsOverviewFragment cof
                && binding.secondaryFragment == null
                && optional.isPresent()) {
            overviewFragmentInstance = cof;
            Log.d(Config.LOGTAG, "moving ConversationFragment from secondary to main");
            fragmentManager.popBackStackImmediate();
            final var remove = fragmentManager.beginTransaction();
            remove.remove(optional.get());
            remove.commitNow();
            final var transaction = fragmentManager.beginTransaction();
            transaction.replace(R.id.main_fragment, optional.get());
            transaction.addToBackStack(null);
            transaction.commitAllowingStateLoss();
            return;
        }
        if (existing != null && binding.secondaryFragment == null) {
            return;
        }
        overviewFragmentInstance = new ConversationsOverviewFragment();
        // Seed the initial filter to match the visible tab so the first
        // refresh() doesn't show all conversations under the "Direct" tab
        // before updateFilterTabs() gets a chance to push the right filter.
        final boolean tabsEnabled = android.preference.PreferenceManager
                .getDefaultSharedPreferences(this)
                .getBoolean("chat_filter_tabs", getResources().getBoolean(R.bool.chat_filter_tabs));
        overviewFragmentInstance.setFilter(tabsEnabled
                ? ConversationsOverviewFragment.FILTER_DIRECT
                : ConversationsOverviewFragment.FILTER_ALL);
        final var transaction = fragmentManager.beginTransaction();
        transaction.replace(R.id.main_fragment, overviewFragmentInstance);
        transaction.commitAllowingStateLoss();
    }

    void invalidateActionBarTitle() {
        final ActionBar actionBar = getSupportActionBar();
        if (actionBar == null) {
            return;
        }
        final var fragmentManager = getSupportFragmentManager();
        final Fragment mainFragment = fragmentManager.findFragmentById(R.id.main_fragment);
        if (mainFragment instanceof ConversationFragment conversationFragment) {
            final Conversation conversation = conversationFragment.getConversation();
            if (conversation != null) {
                binding.searchBarContainer.setVisibility(android.view.View.GONE);
                binding.filterTabs.setVisibility(android.view.View.GONE);
                // Normal size and color for chat titles
                binding.toolbar.setTitleTextAppearance(this,
                        com.google.android.material.R.style.TextAppearance_Material3_TitleMedium);
                binding.toolbar.setTitleTextColor(
                        com.google.android.material.color.MaterialColors.getColor(
                                binding.toolbar,
                                com.google.android.material.R.attr.colorOnSurface));
                setTitleAndSubtitle(actionBar, conversation, true);
                return;
            }
        }
        // On the conversation list overview: hide the chat-mode avatar.
        // Search bar visibility is owned by setSearchBarInputMode() — don't
        // force it visible here, otherwise any refreshUi() call (triggered
        // by mark-as-read etc. when scrolling) would silently re-open the
        // inline search bar the user hadn't summoned.
        binding.toolbarAvatarFrame.setVisibility(android.view.View.GONE);
        binding.toolbarAvatarPresenceDot.setVisibility(android.view.View.GONE);
        binding.toolbar.setTitleMarginStart(0);
        updateFilterTabs();
        // Branding title: bigger font, green in light / white in dark
        binding.toolbar.setTitleTextAppearance(this, R.style.TextAppearance_Conversations_BrandTitle);
        if (Activities.isNightMode(this)) {
            binding.toolbar.setTitleTextColor(0xFFFFFFFF);
        } else {
            binding.toolbar.setTitleTextColor(0xFF008268);
        }
        final Fragment secondaryFragment =
                fragmentManager.findFragmentById(R.id.secondary_fragment);
        if (secondaryFragment instanceof ConversationFragment conversationFragment) {
            final Conversation conversation = conversationFragment.getConversation();
            if (conversation != null) {
                setTitleAndSubtitle(actionBar, conversation, false);
            } else {
                actionBar.setTitle(getString(R.string.title_chats));
            }
        } else {
            actionBar.setTitle(getString(R.string.title_chats));
            actionBar.setSubtitle(null);
        }
        actionBar.setDisplayHomeAsUpEnabled(false);
        ToolbarUtils.resetActionBarOnClickListeners(binding.toolbar);
    }

    /**
     * Subtitle text for a 1:1 contact, applying the offline-grace rule.
     * The decision (full / suppress-online / blank) lives on
     * {@link XmppConnectionService#getPresenceVisibility}, shared with
     * {@code CompanionManager.buildSingleSubtitle} so the Android UI and
     * the web companion agree on when cached presence is too stale to
     * show.
     */
    public CharSequence presenceSubtitle(final Account account, final Contact contact) {
        if (account == null || contact == null) return null;
        if (xmppConnectionService == null) return null;
        final var visibility = xmppConnectionService.getPresenceVisibility(account);
        switch (visibility) {
            case BLANK:
                return null;
            case SUPPRESS_ONLINE:
                return UIHelper.lastUserInteraction(
                        this, contact.getLastUserInteraction(),
                        /* suppressOnline= */ true);
            case FULL:
            default:
                return UIHelper.lastUserInteraction(
                        this, contact.getLastUserInteraction());
        }
    }

    private void setTitleAndSubtitle(
            final ActionBar actionBar, final Conversation conversation, final boolean clickable) {
        actionBar.setTitle(conversation.getName());
        if (conversation.getMode() == Conversational.MODE_SINGLE && this.mShowLastUserInteraction) {
            final var contact = conversation.getContact();
            actionBar.setSubtitle(
                    presenceSubtitle(conversation.getAccount(), contact));
        } else if (conversation.getMode() == Conversation.MODE_MULTI) {
            final var mucOptions = conversation.getMucOptions();
            final var userCount = mucOptions.getUserCount();
            if (mucOptions.isPrivateAndNonAnonymous() || userCount < 1) {
                actionBar.setSubtitle(null);
            } else {
                actionBar.setSubtitle(
                        getResources()
                                .getQuantityString(R.plurals.x_participants, userCount, userCount));
            }
        } else {
            actionBar.setSubtitle(null);
        }
        actionBar.setDisplayHomeAsUpEnabled(true);
        // Show avatar in toolbar for all chats (back, avatar, title)
        // But not when selection bar is covering the toolbar
        final boolean selectionActive = binding.selectionBar.getVisibility() == android.view.View.VISIBLE;
        binding.toolbarAvatarFrame.setVisibility(selectionActive ? android.view.View.GONE : android.view.View.VISIBLE);
        binding.toolbarAvatarFrame.setElevation(8f);
        // The toolbar avatar is tap-only — keep it out of the D-pad order so a
        // reconnect/refresh (which transiently drops focus) can't park the
        // highlight on it instead of the compose field.
        binding.toolbarAvatarFrame.setFocusable(false);
        binding.toolbarAvatar.setFocusable(false);
        // Toolbar avatar presence dot
        final boolean showDotOnToolbar = android.preference.PreferenceManager
                .getDefaultSharedPreferences(this)
                .getBoolean(eu.siacs.conversations.AppSettings.SHOW_PRESENCE_DOTS, true);
        if (showDotOnToolbar && !selectionActive && conversation.getMode() == Conversational.MODE_SINGLE) {
            final var contact = conversation.getContact();
            final int dotRes = contact == null ? 0
                    : UIHelper.presenceDotDrawable(contact.getShownStatus());
            if (dotRes != 0) {
                binding.toolbarAvatarPresenceDot.setBackgroundResource(dotRes);
                binding.toolbarAvatarPresenceDot.setElevation(9f);
                binding.toolbarAvatarPresenceDot.setVisibility(android.view.View.VISIBLE);
            } else {
                binding.toolbarAvatarPresenceDot.setVisibility(android.view.View.GONE);
            }
        } else {
            binding.toolbarAvatarPresenceDot.setVisibility(android.view.View.GONE);
        }
        AvatarWorkerTask.loadAvatar(conversation, binding.toolbarAvatar, R.dimen.avatar_on_toolbar);
        updateToolbarAvatarStoryRing(conversation);
        final float density = getResources().getDisplayMetrics().density;
        binding.toolbar.setTitleMarginStart((int) (44 * density));
        if (clickable) {
            ToolbarUtils.setActionBarOnClickListener(
                    binding.toolbar, (v) -> openConversationDetails(conversation));
        }
    }

    private void updateToolbarAvatarStoryRing(final Conversation conversation) {
        try {
            if (!hasConnectedAccount()) {
                clearToolbarAvatarRing();
                binding.toolbarAvatar.setOnClickListener(v -> openConversationDetails(conversation));
                return;
            }
            final var xmppConnection = conversation.getAccount().getXmppConnection();
            if (xmppConnection == null) {
                clearToolbarAvatarRing();
                binding.toolbarAvatar.setOnClickListener(v -> openConversationDetails(conversation));
                return;
            }
            final var storyManager = xmppConnection.getManager(StoryManager.class);
            final Jid contactJid = conversation.getMode() == Conversational.MODE_SINGLE
                    ? conversation.getContact().getAddress().asBareJid()
                    : conversation.getAddress().asBareJid();
            if (storyManager.hasActiveStories(contactJid)
                    && !storyManager.isContactHidden(contactJid)) {
                final boolean isOwnAccount = contactJid.equals(
                        conversation.getAccount().getJid().asBareJid());
                // Ring on the frame; avatar shrinks from 40dp → 36dp so its
                // circular shape clip recomputes cleanly when the ring is
                // toggled (setPadding alone left the first-bind frame as a
                // square because the bg fill wasn't re-clipped in time).
                final boolean hasViewOnce = !isOwnAccount
                        && storyManager.hasUnviewedViewOnceStories(contactJid);
                final int ringRes;
                if (hasViewOnce) {
                    ringRes = R.drawable.avatar_ring_view_once;
                } else if (!isOwnAccount && storyManager.hasUnviewedStories(contactJid)) {
                    ringRes = R.drawable.avatar_ring_unviewed;
                } else {
                    ringRes = R.drawable.avatar_ring_viewed;
                }
                binding.toolbarAvatarFrame.setBackgroundResource(ringRes);
                setToolbarAvatarSize(true);
                binding.toolbarAvatar.setOnClickListener(v -> {
                    if (!hasConnectedAccount()) {
                        android.widget.Toast.makeText(this,
                                R.string.account_status_offline, android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                    clearSearch();
                    final Intent intent = new Intent(this, StoryViewerActivity.class);
                    intent.putExtra(StoryViewerActivity.EXTRA_CONTACT_JID, contactJid.toString());
                    // Mixed: play view-once stories first, then close. Once
                    // consumed the ring turns green and the next tap plays normal.
                    if (hasViewOnce) {
                        intent.putExtra(StoryViewerActivity.EXTRA_VIEW_ONCE_FILTER, "viewonce");
                    }
                    startActivity(intent);
                });
            } else {
                clearToolbarAvatarRing();
                binding.toolbarAvatar.setOnClickListener(v -> openConversationDetails(conversation));
            }
        } catch (final Exception e) {
            clearToolbarAvatarRing();
            binding.toolbarAvatar.setOnClickListener(v -> openConversationDetails(conversation));
        }
    }

    private void clearToolbarAvatarRing() {
        binding.toolbarAvatarFrame.setBackground(null);
        setToolbarAvatarSize(false);
    }

    private void setToolbarAvatarSize(final boolean ringActive) {
        final float density = getResources().getDisplayMetrics().density;
        final int outerPx = (int) (40 * density);
        // 4dp inset on each side: ~1dp visible stroke (the outer half of
        // the 2dp <shape><stroke> overflows the bounds and clips) + 3dp
        // gap. Same proportions as the chat-list ring (56→48).
        final int innerPx = (int) (32 * density);
        final int target = ringActive ? innerPx : outerPx;
        final android.view.ViewGroup.LayoutParams lp = binding.toolbarAvatar.getLayoutParams();
        if (lp.width != target || lp.height != target) {
            lp.width = target;
            lp.height = target;
            if (lp instanceof android.widget.FrameLayout.LayoutParams flp) {
                flp.gravity = android.view.Gravity.CENTER;
            }
            binding.toolbarAvatar.setLayoutParams(lp);
        }
    }

    private void setupFilterTabs() {
        final boolean tabsEnabled = android.preference.PreferenceManager
                .getDefaultSharedPreferences(this)
                .getBoolean("chat_filter_tabs", getResources().getBoolean(R.bool.chat_filter_tabs));
        buildFilterTabs(tabsEnabled);
        addFilterTabListener();
        updateSearchBarLabel();
    }

    /**
     * (Re)create the filter tabs for the current mode. 3-tab: Direct, Group,
     * Story. 2-tab: Chat, Story — with the Group tab genuinely ABSENT, not a
     * zero-width hidden tab. A zero-width tab made TabLayout's
     * {@code childrenNeedLayout()} permanently true, which made the selection
     * indicator snap instead of animate; building only the visible tabs keeps
     * the indicator glide identical in both modes.
     */
    private void buildFilterTabs(final boolean tabsEnabled) {
        tabsBuilding = true;
        try {
            binding.filterTabs.removeAllTabs();
            if (tabsEnabled) {
                addFilterTab(R.string.tab_direct, true);
                addFilterTab(R.string.tab_group, false);
                addFilterTab(R.string.tab_story, false);
            } else {
                addFilterTab(R.string.tab_chat, true);
                addFilterTab(R.string.tab_story, false);
            }
        } finally {
            tabsBuilding = false;
        }
    }

    private void addFilterTab(final int labelRes, final boolean selected) {
        final var tab = binding.filterTabs.newTab();
        final var view = getLayoutInflater().inflate(R.layout.tab_filter_badge, null);
        final android.widget.TextView title = view.findViewById(R.id.tab_title);
        title.setText(labelRes);
        tab.setCustomView(view);
        binding.filterTabs.addTab(tab);
        if (tab.view != null) {
            // D-pad "tick" when Left/Right switch tabs follows the navigation-sound
            // master switch.
            tab.view.setSoundEffectsEnabled(new AppSettings(this).isNavigationSounds());
            // Equal-weight fill so tabs split the width evenly (½ / ½ or ⅓ each).
            tab.view.setLayoutParams(new android.widget.LinearLayout.LayoutParams(
                    0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        title.setTextColor(selected
                ? com.google.android.material.color.MaterialColors.getColor(
                        binding.filterTabs, androidx.appcompat.R.attr.colorPrimary)
                : com.google.android.material.color.MaterialColors.getColor(
                        binding.filterTabs, com.google.android.material.R.attr.colorOnSurfaceVariant));
    }

    private void addFilterTabListener() {
        binding.filterTabs.clearOnTabSelectedListeners();
        binding.filterTabs.addOnTabSelectedListener(
                new com.google.android.material.tabs.TabLayout.OnTabSelectedListener() {
                    @Override
                    public void onTabSelected(com.google.android.material.tabs.TabLayout.Tab tab) {
                        // Ignore the auto-selection TabLayout fires while we're
                        // (re)building tabs — at that point only one tab exists, so
                        // pos == getTabCount()-1 would be misread as the Story tab
                        // and run a fragment transaction during onCreate (crash).
                        if (tabsBuilding) {
                            return;
                        }
                        // Any tab switch (Direct / Group / Stories) clears an
                        // active chat selection.
                        final var overviewForSelection = getOverviewFragment();
                        if (overviewForSelection != null) {
                            overviewForSelection.exitMultiSelectIfActive();
                        }
                        setTabTitleColor(tab, true);
                        final int pos = tab.getPosition();
                        final boolean goingRight = pos > previousTabPosition;
                        previousTabPosition = pos;
                        // Search bar persists across tab switches. The
                        // TextWatcher only routes new keystrokes to the
                        // active tab's fragment, so the *other* fragment
                        // never received the existing query — re-route it
                        // here so the now-visible list immediately reflects
                        // whatever's in the search input.
                        if (binding.searchBarInput.getVisibility()
                                == android.view.View.VISIBLE) {
                            final CharSequence text = binding.searchBarInput.getText();
                            final String query = text == null ? "" : text.toString();
                            final boolean toStoryTab =
                                    pos == binding.filterTabs.getTabCount() - 1;
                            if (toStoryTab) {
                                if (storiesFragment != null && storiesFragment.isAdded()) {
                                    storiesFragment.filterStories(query);
                                }
                            } else {
                                final var overview = getOverviewFragment();
                                if (overview != null) {
                                    overview.setSearchQuery(query);
                                }
                            }
                        }
                        if (pos == binding.filterTabs.getTabCount() - 1) {
                            runTabSharedAxis(goingRight, () -> showStoriesFragment(goingRight));
                        } else {
                            final boolean tabsEnabled = android.preference.PreferenceManager
                                    .getDefaultSharedPreferences(ConversationsActivity.this)
                                    .getBoolean("chat_filter_tabs", getResources().getBoolean(R.bool.chat_filter_tabs));
                            final int filter;
                            if (!tabsEnabled) {
                                // 2-tab mode: Chat shows all
                                filter = ConversationsOverviewFragment.FILTER_ALL;
                            } else {
                                filter = pos == 0
                                        ? ConversationsOverviewFragment.FILTER_DIRECT
                                        : ConversationsOverviewFragment.FILTER_GROUP;
                            }
                            // Check if we're switching between Direct/Group (no fragment swap needed)
                            final var currentMain = getSupportFragmentManager().findFragmentById(R.id.main_fragment);
                            final boolean isOverviewVisible = overviewFragmentInstance != null
                                    && overviewFragmentInstance.isAdded()
                                    && !overviewFragmentInstance.isHidden();
                            if (isOverviewVisible && !(currentMain instanceof StoriesFragment && !currentMain.isHidden())) {
                                // Direct <-> Group: re-filter in place, then slide+fade in.
                                runTabSharedAxis(goingRight, () -> {
                                    animateFilterChange(filter, goingRight);
                                    if (overviewFragmentInstance != null) {
                                        overviewFragmentInstance.forceListLayout();
                                    }
                                });
                            } else {
                                runTabSharedAxis(goingRight,
                                        () -> hideStoriesFragment(filter, goingRight));
                            }
                        }
                        updateSearchBarLabel();
                    }
                    @Override
                    public void onTabUnselected(com.google.android.material.tabs.TabLayout.Tab tab) {
                        setTabTitleColor(tab, false);
                    }
                    @Override
                    public void onTabReselected(com.google.android.material.tabs.TabLayout.Tab tab) {}
                });
    }

    private void updateFilterTabs() {
        final boolean tabsEnabled = android.preference.PreferenceManager
                .getDefaultSharedPreferences(this)
                .getBoolean("chat_filter_tabs", getResources().getBoolean(R.bool.chat_filter_tabs));
        // Always show tabs (story tab always visible), but adjust content
        binding.filterTabs.setVisibility(android.view.View.VISIBLE);

        // If the mode changed at runtime (split-tabs toggled without a full
        // recreate), rebuild so the tab SET matches — no zero-width hidden tab,
        // which is what froze the indicator animation in 2-tab mode.
        final int wantCount = tabsEnabled ? 3 : 2;
        if (binding.filterTabs.getTabCount() != wantCount) {
            binding.filterTabs.clearOnTabSelectedListeners();
            buildFilterTabs(tabsEnabled);
            addFilterTabListener();
            previousTabPosition = 0;
        }
        binding.filterTabs.setTabMode(com.google.android.material.tabs.TabLayout.MODE_FIXED);
        binding.filterTabs.setTabGravity(com.google.android.material.tabs.TabLayout.GRAVITY_FILL);

        final int storyPos = binding.filterTabs.getTabCount() - 1;
        final int selectedTab = binding.filterTabs.getSelectedTabPosition();
        final boolean storySelected = selectedTab == storyPos;
        final int filter = !tabsEnabled
                ? ConversationsOverviewFragment.FILTER_ALL
                : (selectedTab == 1
                        ? ConversationsOverviewFragment.FILTER_GROUP
                        : ConversationsOverviewFragment.FILTER_DIRECT);
        // Reconcile the VISIBLE fragment with the selected tab. After a runtime
        // rebuild (e.g. toggling split-tabs while on Stories), the strip resets to
        // tab 0 but the Stories fragment may still be showing — swap it out so the
        // content matches the tab instead of waiting for a manual tab switch.
        final boolean storyVisible = storiesFragment != null
                && storiesFragment.isAdded() && !storiesFragment.isHidden();
        if (storySelected) {
            if (!storyVisible) {
                showStoriesFragment(false);
            }
        } else if (storyVisible) {
            hideStoriesFragment(filter, false);
        } else {
            final var overview = getOverviewFragment();
            if (overview != null) {
                overview.setFilter(filter);
            }
        }
        final var fragment = getOverviewFragment();
        if (fragment != null) {
            final int directUnread = fragment.getUnreadDirectCount();
            final int groupUnread = fragment.getUnreadGroupCount();
            if (tabsEnabled) {
                updateTabBadge(0, directUnread);
                updateTabBadge(1, groupUnread);
            } else {
                updateTabBadge(0, directUnread + groupUnread);
            }
        }
        updateTabBadge(storyPos, countContactsWithUnviewedStories());
        updateSearchBarLabel();
        maybeFocusInitialTab();
    }

    /**
     * First-launch focus: drop keyboard focus on the selected filter tab so the
     * user starts "on the tab switcher" (Down enters the list, Left/Right switch
     * tabs) instead of on the first chat row. The tabs start GONE and become
     * visible only once the overview is ready (after the list may already have
     * grabbed focus), so this retries briefly until the tab strip is laid out
     * and then steals focus onto it. No-op in touch mode and after it lands.
     */
    private void maybeFocusInitialTab() {
        if (!pendingInitialTabFocus) {
            return;
        }
        attemptInitialTabFocus(0);
    }

    private void attemptInitialTabFocus(final int attempt) {
        if (!pendingInitialTabFocus || binding == null || binding.filterTabs == null) {
            return;
        }
        // The user has already engaged with search (e.g. typed on the Stories
        // tab before the connection finished). The first-launch tab focus must
        // not yank focus out of the open search field when a late updateFilterTabs
        // (on connect) finally fires — abandon it.
        if (binding.searchBarInput != null
                && (binding.searchBarInput.getVisibility() == android.view.View.VISIBLE
                        || getCurrentFocus() == binding.searchBarInput)) {
            pendingInitialTabFocus = false;
            return;
        }
        // Touch users don't want a focus ring; leave the flag set so a later
        // pass (in non-touch mode) can still take it.
        if (!binding.filterTabs.isInTouchMode()
                && binding.filterTabs.getVisibility() == android.view.View.VISIBLE
                && binding.filterTabs.getWidth() > 0) {
            final int pos = Math.max(0, binding.filterTabs.getSelectedTabPosition());
            final var tab = binding.filterTabs.getTabAt(pos);
            if (tab != null && tab.view != null) {
                tab.view.setFocusable(true);
                if (tab.view.requestFocus()) {
                    pendingInitialTabFocus = false;
                    return;
                }
            }
        }
        if (attempt < 8) {
            binding.filterTabs.postDelayed(() -> attemptInitialTabFocus(attempt + 1), 50);
        }
    }

    /**
     * Number of distinct contacts whose stories include at least one
     * unviewed item — i.e., the same population the StoriesFragment's
     * "Recent" section shows. Mirrors {@code StoriesFragment.rebuildAdapter}
     * filter (unviewed AND not user-hidden) so the tab badge and the
     * Recent list count agree. Hidden state is global across accounts
     * (see {@code StoriesFragment.anyStoryManager}); de-duplicate by
     * bare JID in case the same contact is reachable via more than one
     * of the user's accounts.
     */
    private int countContactsWithUnviewedStories() {
        if (xmppConnectionService == null) return 0;
        // User-controlled toggle (Settings → Interface → "Hide
        // stories tab counter"). Returning 0 hides the badge entirely
        // — updateTabBadge collapses the view when count == 0.
        if (android.preference.PreferenceManager
                .getDefaultSharedPreferences(this)
                .getBoolean("hide_stories_badge", false)) {
            return 0;
        }
        // Match StoriesFragment's visibility: it hides ALL contact stories only
        // when NO account is connected (global offline), but still shows stories
        // from individually-offline-but-enabled accounts as long as some account
        // is online. So gate the badge on the same global state, not per-account.
        if (!hasConnectedAccount()) {
            return 0;
        }
        // Pre-collect every JID the user owns so we don't badge their
        // OWN posted stories as "new" — they're the author, the items
        // are viewed-by-definition. Skipping at count time avoids
        // touching StoryManager's viewed-set semantics (which other
        // surfaces rely on to render "your story" differently).
        // Only ENABLED accounts count as "own" — matching StoriesFragment. A
        // disabled second account (A) is treated as a normal contact by the
        // enabled one (B), so A's unviewed story to B both shows in the tab and
        // must badge. Building ownJids from all accounts wrongly excluded it.
        final java.util.Set<String> ownJids = new java.util.HashSet<>();
        for (final var account : xmppConnectionService.getAccounts()) {
            final var state = account.getStatus();
            if (state == eu.siacs.conversations.entities.Account.State.DISABLED
                    || state == eu.siacs.conversations.entities.Account.State.LOGGED_OUT) {
                continue;
            }
            final var jid = account.getJid();
            if (jid != null) ownJids.add(jid.asBareJid().toString());
        }
        final java.util.Set<String> seenJids = new java.util.HashSet<>();
        for (final var account : xmppConnectionService.getAccounts()) {
            // Match StoriesFragment exactly: only enabled accounts contribute —
            // disabled / logged-out accounts show no stories, so they badge none.
            final var state = account.getStatus();
            if (state == eu.siacs.conversations.entities.Account.State.DISABLED
                    || state == eu.siacs.conversations.entities.Account.State.LOGGED_OUT) {
                continue;
            }
            final var connection = account.getXmppConnection();
            if (connection == null) continue;
            final eu.siacs.conversations.xmpp.manager.StoryManager mgr;
            try {
                mgr = connection.getManager(
                        eu.siacs.conversations.xmpp.manager.StoryManager.class);
            } catch (final Exception ignored) {
                continue;
            }
            if (mgr == null) continue;
            for (final eu.siacs.conversations.entities.ContactStories cs
                    : mgr.getContactStories()) {
                if (!cs.hasUnviewed()) continue;
                if (mgr.isContactHidden(cs.getContact())) continue;
                final String bare = cs.getContact().asBareJid().toString();
                if (ownJids.contains(bare)) continue;
                seenJids.add(bare);
            }
        }
        return seenJids.size();
    }

    private void setTabTitleColor(com.google.android.material.tabs.TabLayout.Tab tab, boolean selected) {
        if (tab == null || tab.getCustomView() == null) return;
        final android.widget.TextView title = tab.getCustomView().findViewById(R.id.tab_title);
        if (title == null) return;
        title.setTextColor(selected
                ? com.google.android.material.color.MaterialColors.getColor(
                        binding.filterTabs, androidx.appcompat.R.attr.colorPrimary)
                : com.google.android.material.color.MaterialColors.getColor(
                        binding.filterTabs, com.google.android.material.R.attr.colorOnSurfaceVariant));
    }

    private void updateTabBadge(int position, int count) {
        final var tab = binding.filterTabs.getTabAt(position);
        if (tab == null || tab.getCustomView() == null) return;
        final var badge =
                (eu.siacs.conversations.ui.widget.UnreadCountCustomView)
                        tab.getCustomView().findViewById(R.id.tab_badge);
        if (badge == null) return;
        if (count > 0) {
            badge.setUnreadCount(count);
            badge.setVisibility(android.view.View.VISIBLE);
        } else {
            badge.setVisibility(android.view.View.GONE);
        }
    }

    // Live check used by the swipe gesture detector — process-restoration
    // paths can leave overviewFragmentInstance/storiesFragment null even
    // while the FragmentManager has the correct fragment attached. The
    // detector previously short-circuited on those stale-null fields and
    // silently no-op'd swipes until the user tapped a tab to repopulate.
    private boolean isOverviewOrStoriesShowing() {
        for (final var f : getSupportFragmentManager().getFragments()) {
            if ((f instanceof ConversationsOverviewFragment
                            || f instanceof StoriesFragment)
                    && f.isAdded() && !f.isHidden()) {
                return true;
            }
        }
        return false;
    }

    // Repopulates the fragment-instance fields from the current
    // FragmentManager state. Cheap (O(n) on a tiny list, early-exits once
    // both fields are set). Wired to the back-stack-changed listener so a
    // back-out from a conversation refreshes refs without waiting for a
    // tab tap.
    /**
     * After a chat is backed out of (single-pane), the IME can stay bound to the
     * now-destroyed compose EditText — so a physical keyboard keeps committing
     * keystrokes into the dead editor and they never reach dispatchKeyEvent /
     * type-to-search. Moving keyboard focus onto the overview list forces the IME
     * to release the old editor. Only acts when the overview is foreground and the
     * search bar isn't already open.
     */
    private void releaseStaleImeOnOverview() {
        if (binding == null || !isChatsOverviewForeground()) {
            return;
        }
        if (binding.searchBarInput != null
                && binding.searchBarInput.getVisibility() == android.view.View.VISIBLE) {
            return;
        }
        final var overview = getOverviewFragment();
        if (overview != null) {
            binding.getRoot().post(() -> overview.requestListFocus());
        }
    }

    private void rescanFragmentReferences() {
        if (overviewFragmentInstance != null && storiesFragment != null) return;
        for (final var f : getSupportFragmentManager().getFragments()) {
            if (f instanceof ConversationsOverviewFragment cof
                    && overviewFragmentInstance == null) {
                overviewFragmentInstance = cof;
            } else if (f instanceof StoriesFragment sf && storiesFragment == null) {
                storiesFragment = sf;
            }
        }
    }

    private void ensureFragmentsAdded() {
        final var fragmentManager = getSupportFragmentManager();
        // Recover references from restored fragments to prevent duplicates
        for (final var f : fragmentManager.getFragments()) {
            if (f instanceof ConversationsOverviewFragment cof && overviewFragmentInstance == null) {
                overviewFragmentInstance = cof;
            } else if (f instanceof StoriesFragment sf && storiesFragment == null) {
                storiesFragment = sf;
            }
        }
        if (overviewFragmentInstance != null && overviewFragmentInstance.isAdded()
                && storiesFragment != null && storiesFragment.isAdded()) {
            return;
        }
        if (overviewFragmentInstance == null) {
            overviewFragmentInstance = new ConversationsOverviewFragment();
        }
        if (storiesFragment == null) {
            storiesFragment = new StoriesFragment();
        }
        final var existing = fragmentManager.findFragmentById(R.id.main_fragment);
        if (existing instanceof ConversationsOverviewFragment cof) {
            overviewFragmentInstance = cof;
            if (!storiesFragment.isAdded()) {
                fragmentManager.beginTransaction()
                        .add(R.id.main_fragment, storiesFragment)
                        .hide(storiesFragment)
                        .commitAllowingStateLoss();
            }
        } else if (existing instanceof StoriesFragment sf) {
            storiesFragment = sf;
            if (!overviewFragmentInstance.isAdded()) {
                fragmentManager.beginTransaction()
                        .add(R.id.main_fragment, overviewFragmentInstance)
                        .hide(overviewFragmentInstance)
                        .commitAllowingStateLoss();
            }
        } else {
            final var transaction = fragmentManager.beginTransaction();
            if (existing != null) {
                transaction.remove(existing);
            }
            transaction.add(R.id.main_fragment, overviewFragmentInstance);
            transaction.add(R.id.main_fragment, storiesFragment);
            transaction.hide(storiesFragment);
            transaction.commitAllowingStateLoss();
            storiesFragment.setMenuVisibility(false);
        }
    }

    private void showStoriesFragment(final boolean fromRight) {
        // Leaving the chats for Stories drops any active chat selection (moving
        // between Direct/Group keeps it — that's handled by animateFilterChange,
        // not here).
        if (overviewFragmentInstance != null) {
            overviewFragmentInstance.exitMultiSelectIfActive();
        }
        ensureFragmentsAdded();
        // Instant swap — no slide — matching every other tab change. The slide-out
        // here drew the overview while it still showed the previous filter (e.g.
        // Direct) and left that rendering cached on the view; on the way back from
        // Stories to a DIFFERENT filter (Group) that stale Direct frame flashed
        // before the Group content drew. (Logcat proved the list data was already
        // Group — the flash was leftover pixels, not a rebind.) Not capturing that
        // rendering in the first place removes the flash at the source.
        swapToStories();
    }

    private void swapToStories() {
        final var fragmentManager = getSupportFragmentManager();
        final var transaction = fragmentManager.beginTransaction();
        transaction.hide(overviewFragmentInstance);
        transaction.show(storiesFragment);
        transaction.commitAllowingStateLoss();
        fragmentManager.executePendingTransactions();
        overviewFragmentInstance.setMenuVisibility(false);
        storiesFragment.setMenuVisibility(true);
        invalidateOptionsMenu();
        if (xmppConnectionService != null && storiesFragment.isAdded()) {
            storiesFragment.onBackendConnected();
        }
        pinFocusToSelectedTab();
    }

    private void hideStoriesFragment(final int filter, final boolean fromRight) {
        if (storiesFragment != null && storiesFragment.isAdded()) {
            storiesFragment.dismissRetrySnackbar();
        }
        ensureFragmentsAdded();
        // Instant swap — no slide — matching the Direct<->Group tab change, which
        // was made instant for exactly this reason. The overview's list still held
        // the previous filter's rows (e.g. Direct) while Stories was up; they only
        // rebind to the target filter (Group) on the next layout pass. A slide-in
        // animates the view while that rebind is still pending, so the old Direct
        // rows flash mid-slide before flipping. swapToOverview re-filters BEFORE
        // showing, so the first frame is already correct and there's no animation
        // left to expose a stale frame.
        swapToOverview(filter);
    }

    private void swapToOverview(final int filter) {
        final var fragmentManager = getSupportFragmentManager();
        final var transaction = fragmentManager.beginTransaction();
        transaction.hide(storiesFragment);
        transaction.show(overviewFragmentInstance);
        transaction.commitAllowingStateLoss();
        fragmentManager.executePendingTransactions();
        // The overview is now VISIBLE but hasn't drawn yet — frames render on the
        // next Choreographer tick, not synchronously here. Apply the filter and
        // force the list to rebind to the target rows NOW, before this method
        // returns, so the FIRST frame ever drawn already shows the target filter
        // (e.g. Group) and never the previous one (Direct) for a frame. Filtering
        // while still hidden didn't work — a GONE list skips layout, so the forced
        // rebind was a no-op and the stale rows painted on the way in. Doing it
        // once the list is visible (and full-size) is what the in-place Direct<->
        // Group path already does flash-free.
        overviewFragmentInstance.setFilter(filter);
        overviewFragmentInstance.forceListLayout();
        storiesFragment.setMenuVisibility(false);
        overviewFragmentInstance.setMenuVisibility(true);
        invalidateOptionsMenu();
        pinFocusToSelectedTab();
    }

    private GestureDetector tabSwipeDetector;
    private boolean swipeInProgress = false;
    // Set once the current gesture's vertical motion crosses the lock
    // threshold first — at that point a SwipeRefreshLayout (Stories tab
    // pull-to-refresh) or RecyclerView list scroll has already engaged.
    // Forcing a tab swap from under it would leave the refresh spinner
    // frozen mid-pull, so we leave the gesture alone.
    private boolean gestureLockedVertical = false;

    private void setupTabSwipeGesture() {
        tabSwipeDetector = new GestureDetector(this,
                new GestureDetector.SimpleOnGestureListener() {
                    private static final int SWIPE_THRESHOLD = 100;
                    private static final int SWIPE_VELOCITY_THRESHOLD = 100;
                    private static final int VERTICAL_LOCK_THRESHOLD = 30;

                    @Override
                    public boolean onDown(MotionEvent e) {
                        swipeInProgress = false;
                        gestureLockedVertical = false;
                        return false;
                    }

                    @Override
                    public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                        if (e1 == null || e2 == null) return false;
                        // Only intercept swipes on the overview/stories tabs, not inside a conversation.
                        // Queries the FragmentManager live so a stale-null field after
                        // process restoration doesn't silently disable swipes.
                        if (!isOverviewOrStoriesShowing()) {
                            return false;
                        }
                        if (gestureLockedVertical) return false;
                        final float diffX = Math.abs(e2.getX() - e1.getX());
                        final float diffY = Math.abs(e2.getY() - e1.getY());
                        // Vertical-first commitment: once the gesture has
                        // travelled meaningfully down (refresh / list
                        // scroll engaged), don't allow horizontal motion
                        // later in the same gesture to hijack it for a
                        // tab swap.
                        if (diffY > VERTICAL_LOCK_THRESHOLD && diffY > diffX) {
                            gestureLockedVertical = true;
                            return false;
                        }
                        if (diffX > 50 && diffX > diffY) {
                            // Only claim the gesture if there's actually a
                            // tab to land on in this direction — otherwise
                            // the ACTION_CANCEL dispatched to children would
                            // collapse e.g. the chat-row swipe-to-mark-read
                            // mid-drag for no visible benefit. Finger right
                            // (diffX > 0) → previous tab; finger left → next.
                            final boolean userSwipedRight = (e2.getX() - e1.getX()) > 0;
                            final boolean wantsForward = !userSwipedRight;
                            // A right-swipe that began on a row avatar is the
                            // mark-read gesture — don't steal it for a
                            // previous-tab swap. Left-swipes (next tab) from
                            // the avatar aren't mark-read, so they still swap.
                            final boolean avatarMarkRead =
                                    userSwipedRight && isAvatarMarkReadArmed();
                            if (!avatarMarkRead && hasVisibleTabInDirection(wantsForward)) {
                                swipeInProgress = true;
                            }
                        }
                        return false;
                    }

                    @Override
                    public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                        if (e1 == null || e2 == null) return false;
                        if (gestureLockedVertical) return false;
                        final float diffX = e2.getX() - e1.getX();
                        final float diffY = e2.getY() - e1.getY();
                        if (Math.abs(diffX) > Math.abs(diffY)
                                && Math.abs(diffX) > SWIPE_THRESHOLD
                                && Math.abs(velocityX) > SWIPE_VELOCITY_THRESHOLD) {
                            // Only switch tabs when on the overview/stories, not inside a conversation.
                            if (!isOverviewOrStoriesShowing()) {
                                return false;
                            }
                            final boolean wantsForward = diffX < 0;
                            // A right-fling (diffX > 0) that began on a row
                            // avatar is the mark-read gesture — leave it for
                            // the chat-row swipe handler instead of swapping
                            // to the previous tab.
                            if (diffX > 0 && isAvatarMarkReadArmed()) {
                                return false;
                            }
                            if (!hasVisibleTabInDirection(wantsForward)) {
                                // No tab in that direction (e.g. swipe-right
                                // on the leftmost tab). Don't claim the
                                // fling so the chat-row swipe handler keeps
                                // its gesture.
                                return false;
                            }
                            swipeInProgress = true;
                            selectNextVisibleTab(
                                    binding.filterTabs.getSelectedTabPosition(),
                                    wantsForward);
                            return true;
                        }
                        return false;
                    }
                });
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        final int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            // Safety net for a stale latched flag from an interrupted prior gesture
            // (multi-touch tail, system preemption, mid-fling fragment swap).
            swipeInProgress = false;
        }
        if (tabSwipeDetector != null) {
            tabSwipeDetector.onTouchEvent(ev);
        }
        if (swipeInProgress) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                swipeInProgress = false;
            }
            // Cancel the touch for children so no click fires
            final MotionEvent cancel = MotionEvent.obtain(ev);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);
            cancel.recycle();
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    private int getVisibleTabCount() {
        int count = 0;
        for (int i = 0; i < binding.filterTabs.getTabCount(); i++) {
            final var tab = binding.filterTabs.getTabAt(i);
            if (tab != null && tab.view.getVisibility() == android.view.View.VISIBLE) {
                count++;
            }
        }
        return count;
    }

    private void selectNextVisibleTab(final int current, final boolean forward) {
        final int tabCount = binding.filterTabs.getTabCount();
        int next = current;
        while (true) {
            next = forward ? next + 1 : next - 1;
            if (next < 0 || next >= tabCount) return;
            final var tab = binding.filterTabs.getTabAt(next);
            if (tab != null && tab.view.getVisibility() == android.view.View.VISIBLE) {
                binding.filterTabs.selectTab(tab);
                return;
            }
        }
    }

    /** Used by the tab-swipe GestureDetector to decide whether a horizontal
     *  swipe actually has somewhere to land before claiming the gesture —
     *  otherwise the activity would dispatch ACTION_CANCEL to children for
     *  a no-op tab swap and collapse mid-drag gestures (e.g. the chat-row
     *  swipe-to-mark-read on the leftmost tab when a right swipe has no
     *  previous tab to walk to). */
    private boolean hasVisibleTabInDirection(final boolean forward) {
        if (binding == null || binding.filterTabs == null) return false;
        final int current = binding.filterTabs.getSelectedTabPosition();
        final int tabCount = binding.filterTabs.getTabCount();
        if (forward) {
            for (int i = current + 1; i < tabCount; i++) {
                final var tab = binding.filterTabs.getTabAt(i);
                if (tab != null && tab.view.getVisibility() == android.view.View.VISIBLE) {
                    return true;
                }
            }
        } else {
            for (int i = current - 1; i >= 0; i--) {
                final var tab = binding.filterTabs.getTabAt(i);
                if (tab != null && tab.view.getVisibility() == android.view.View.VISIBLE) {
                    return true;
                }
            }
        }
        return false;
    }

    // Material shared-axis (X) tab transition. The content swap runs FIRST so the
    // list is already on the target filter (no stale-frame flash — see
    // swapToOverview), then the container slides in from the travel direction with
    // a fade. Swap-then-animate (not animate-out-then-swap) keeps it robust under
    // rapid tab changes: the swap can never be lost to a cancelled animation.
    private void runTabSharedAxis(final boolean goingRight, final Runnable swap) {
        swap.run();
        final android.widget.FrameLayout container = binding == null ? null : binding.mainFragment;
        if (container == null
                || container.getWidth() <= 0
                || !getLifecycle().getCurrentState()
                        .isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            return;
        }
        final float distance = 28 * getResources().getDisplayMetrics().density;
        container.animate().cancel();
        container.setTranslationX(goingRight ? distance : -distance);
        container.setAlpha(0f);
        container.animate()
                .translationX(0f)
                .alpha(1f)
                // Match TabLayout's indicator glide (~300ms, fast-out-slow-in) so
                // the content and the green line read as one motion.
                .setDuration(300L)
                .setInterpolator(
                        new androidx.interpolator.view.animation.FastOutSlowInInterpolator())
                .start();
    }

    private void animateFilterChange(final int filter, final boolean goingRight) {
        if (overviewFragmentInstance == null || !overviewFragmentInstance.isAdded()) return;
        // Instant swap: the fragment's setFilter() restores this tab's own scroll
        // position (and highlights the first visible row when scrolled), so the
        // previous tab's offset no longer "flashes" through. pinFocusToSelectedTab
        // keeps focus on the tab when the list is at the top; when it's scrolled,
        // setFilter's posted focusFirstVisibleItem() takes focus to the first row.
        overviewFragmentInstance.setFilter(filter);
        // When the restored list is scrolled, setFilter highlights the first
        // visible row — don't pin focus to the tab or it'd steal that highlight.
        if (!overviewFragmentInstance.wasLastFilterScrolled()) {
            pinFocusToSelectedTab();
        }
    }

    private boolean hasConnectedAccount() {
        if (xmppConnectionService == null) return false;
        for (final var account : xmppConnectionService.getAccounts()) {
            if (account.isOnlineAndConnected()) return true;
        }
        return false;
    }

    private boolean isStoryTabActive() {
        return binding.filterTabs.getSelectedTabPosition() == binding.filterTabs.getTabCount() - 1;
    }

    private void setSearchBarInputMode(boolean expanded) {
        if (expanded) {
            // Opening the search via a typed character (type-to-search) is a focus
            // race: the hardware key makes the framework leave touch mode and assign
            // a default focus, and if the list is mid-fling — or bouncing in the
            // overscroll/stretch at the very bottom — it keeps reclaiming focus. The
            // EditText was also just toggled GONE -> VISIBLE, so it isn't laid out
            // yet and a plain post() can fire before layout, silently dropping the
            // requestFocus. Tapping the magnifier never hit this because a touch
            // doesn't trigger the touch-mode-exit default-focus assignment.
            //
            // Make the hand-off deterministic: (1) stop the list's scroll + nested
            // scroll so nothing is animating, (2) clear whoever currently holds
            // focus so it can't compete, then (3) take focus on a guaranteed
            // post-layout callback (OneShotPreDrawListener) rather than post().
            final var overviewForScroll = getOverviewFragment();
            if (overviewForScroll != null) {
                overviewForScroll.stopListScroll();
            }
            binding.searchBarContainer.setVisibility(android.view.View.VISIBLE);
            updateSearchBarLabel();
            binding.searchBarText.setVisibility(android.view.View.GONE);
            binding.searchBarInput.setVisibility(android.view.View.VISIBLE);
            binding.searchBarInput.setText("");
            final android.view.View previouslyFocused = getCurrentFocus();
            if (previouslyFocused != null && previouslyFocused != binding.searchBarInput) {
                previouslyFocused.clearFocus();
            }
            androidx.core.view.OneShotPreDrawListener.add(
                    binding.searchBarInput,
                    () -> {
                        binding.searchBarInput.requestFocus();
                        final var text = binding.searchBarInput.getText();
                        binding.searchBarInput.setSelection(text == null ? 0 : text.length());
                        final var imm = (android.view.inputmethod.InputMethodManager)
                                getSystemService(INPUT_METHOD_SERVICE);
                        if (imm != null) {
                            imm.showSoftInput(
                                    binding.searchBarInput,
                                    android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                        }
                    });
        } else {
            binding.searchBarInput.setVisibility(android.view.View.GONE);
            binding.searchBarInput.setText("");
            binding.searchBarText.setVisibility(android.view.View.VISIBLE);
            // Hide keyboard if open
            final var imm = (android.view.inputmethod.InputMethodManager)
                    getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(binding.searchBarInput.getWindowToken(), 0);
            }
            // Tell the overview fragment to drop any active search.
            final var overview = getOverviewFragment();
            if (overview != null) {
                overview.setSearchQuery(null);
            }
            // Drop any active stories-tab filter too.
            if (storiesFragment != null && storiesFragment.isAdded()) {
                storiesFragment.filterStories(null);
            }
            binding.searchBarContainer.setVisibility(android.view.View.GONE);
        }
        // Sync the back-press callback to the bar's visibility so back
        // closes the search after the IME is dismissed.
        if (searchCloseCallback != null) {
            searchCloseCallback.setEnabled(expanded);
        }
        // Icon in the toolbar magnifier action toggles between
        // ic_search_24dp and ic_close_24dp based on this state.
        invalidateOptionsMenu();
    }

    @Override
    public boolean onMenuOpened(final int featureId, @NonNull final Menu menu) {
        // Kebab overflow tap and the QR-codes submenu tap both flow through
        // here. Close the inline search before the new panel opens so the
        // user isn't left with a search bar lingering behind it.
        clearSearch();
        return super.onMenuOpened(featureId, menu);
    }

    /**
     * Reset the search bar to its initial collapsed state and drop any active
     * filter on the chat or stories list. Idempotent — safe to call when no
     * search is in progress. Invoked when the user opens a chat / contact /
     * story so coming back to the overview shows a fresh, unfiltered list.
     */
    public void clearSearch() {
        // Only do work when there's something to clear; setSearchBarInputMode
        // unconditionally hides the keyboard etc., which is wasteful per call.
        if (binding == null) return;
        final boolean inputVisible =
                binding.searchBarInput.getVisibility() == android.view.View.VISIBLE;
        final boolean hasText =
                binding.searchBarInput.getText() != null
                        && binding.searchBarInput.getText().length() > 0;
        if (inputVisible || hasText) {
            setSearchBarInputMode(false);
        }
    }

    private void updateSearchBarLabel() {
        final int labelRes;
        final int hintRes;
        if (isStoryTabActive()) {
            labelRes = R.string.search_stories_hint;
            hintRes = R.string.search_stories_hint;
        } else {
            final boolean tabsEnabled = android.preference.PreferenceManager
                    .getDefaultSharedPreferences(this)
                    .getBoolean("chat_filter_tabs",
                            getResources().getBoolean(R.bool.chat_filter_tabs));
            if (!tabsEnabled) {
                labelRes = R.string.search_chat;
            } else {
                final int pos = binding.filterTabs.getSelectedTabPosition();
                if (pos == 1) {
                    labelRes = R.string.search_groups;
                } else {
                    labelRes = R.string.search_contacts;
                }
            }
            hintRes = labelRes;
        }
        binding.searchBarText.setText(labelRes);
        binding.searchBarInput.setHint(hintRes);
    }

    /**
     * Called by {@link ConversationsOverviewFragment} the instant a chat-list
     * swipe/touch fully ends. Replays the refreshUiReal() pass that was
     * suppressed during the gesture so the filter-tab badges, title and list
     * all catch up at once — now that no row is being dragged, the rebuild
     * can't flicker anything.
     */
    public void onChatListInteractionFinished() {
        if (pendingRefreshUiReal) {
            pendingRefreshUiReal = false;
            refreshUiReal();
        }
    }

    /**
     * True when the in-flight gesture started on a chat-row avatar, so the
     * overview's right-swipe-to-mark-read is armed. The tab-swipe detector
     * uses this to NOT consume a right-swipe for a "previous tab" swap when
     * the user is actually marking that row read from its avatar.
     */
    private boolean isAvatarMarkReadArmed() {
        final var overview = getOverviewFragment();
        return overview != null && overview.isAvatarSwipeArmed();
    }

    /**
     * The conversation a single-pane chat was opened from, while a Back-restore
     * is still pending (set in openConversation, consumed by the back-stack
     * listener). The overview reads this in onCreateView to suppress the
     * framework's row-0 default focus until it can place focus on this row.
     * Two-pane never restores this way, so report nothing there.
     */
    String peekPendingBackFocusUuid() {
        return binding != null && binding.secondaryFragment == null
                ? lastOpenedConversationUuid
                : null;
    }

    private ConversationsOverviewFragment getOverviewFragment() {
        if (overviewFragmentInstance != null && overviewFragmentInstance.isAdded()) {
            return overviewFragmentInstance;
        }
        final var fragment = getSupportFragmentManager().findFragmentById(R.id.main_fragment);
        if (fragment instanceof ConversationsOverviewFragment f) return f;
        return null;
    }

    private void openConversationDetails(final Conversation conversation) {
        clearSearch();
        // Close any open emoji / attachment panel instantly BEFORE launching
        // details, so the panel is already gone and never shows up in the
        // outgoing-screen transition.
        final var conversationFragment = ConversationFragment.get(this);
        if (conversationFragment != null) {
            conversationFragment.closeOverlays();
        }
        if (conversation.getMode() == Conversational.MODE_MULTI) {
            ConferenceDetailsActivity.open(this, conversation);
        } else {
            final Contact contact = conversation.getContact();
            if (contact.isSelf()) {
                switchToAccount(conversation.getAccount());
            } else {
                switchToContactDetails(contact);
            }
        }
    }

    @Override
    public void onConversationArchived(final Conversation conversation) {
        final var fragmentManager = getSupportFragmentManager();
        final Fragment mainFragment = fragmentManager.findFragmentById(R.id.main_fragment);
        if (mainFragment instanceof ConversationFragment) {
            try {
                fragmentManager.popBackStack();
            } catch (final IllegalStateException e) {
                Log.w(
                        Config.LOGTAG,
                        "state loss while popping back state after archiving conversation",
                        e);
                // this usually means activity is no longer active; meaning on the next open we will
                // run through this again
            }
            return;
        }
        final Fragment secondaryFragment =
                fragmentManager.findFragmentById(R.id.secondary_fragment);
        if (secondaryFragment instanceof ConversationFragment conversationFragment) {
            if (conversationFragment.getConversation() == conversation) {
                final var suggestion =
                        ConversationsOverviewFragment.getSuggestion(this, conversation);
                openConversation(suggestion, null);
            }
        }
    }

    @Override
    public void onConversationsListItemUpdated() {
        final var fragment = getSupportFragmentManager().findFragmentById(R.id.main_fragment);
        if (fragment instanceof ConversationsOverviewFragment overviewFragment) {
            overviewFragment.refresh();
        }
    }

    @Override
    public void switchToConversation(Conversation conversation) {
        Log.d(Config.LOGTAG, "override");
        openConversation(conversation, null);
    }

    @Override
    public void onConversationRead(Conversation conversation, String upToUuid) {
        if (!mActivityPaused && pendingViewIntent.peek() == null) {
            xmppConnectionService.sendReadMarker(conversation, upToUuid);
        } else {
            Log.d(Config.LOGTAG, "ignoring read callback. mActivityPaused=" + mActivityPaused);
        }
    }

    @Override
    public void onAccountUpdate() {
        this.refreshUi();
    }

    @Override
    public void onConversationUpdate() {
        this.refreshUi();
    }

    @Override
    public void onRosterUpdate() {
        this.refreshUi();
    }

    @Override
    public void OnUpdateBlocklist(OnUpdateBlocklist.Status status) {
        this.refreshUi();
    }

    @Override
    public void onShowErrorToast(int resId) {
        runOnUiThread(() -> Toast.makeText(this, resId, Toast.LENGTH_SHORT).show());
    }

    @Override
    public void onShowErrorToast(final String message) {
        if (message == null) {
            return;
        }
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
    }
}
