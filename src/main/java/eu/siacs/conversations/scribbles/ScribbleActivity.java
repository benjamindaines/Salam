package eu.siacs.conversations.scribbles;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.IBinder;
import android.view.View;
import android.view.WindowManager;

import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;

import eu.siacs.conversations.R;
import eu.siacs.conversations.services.XmppConnectionService;
import eu.siacs.conversations.services.XmppConnectionService.XmppConnectionBinder;
import eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager;

public class ScribbleActivity extends AppCompatActivity {
    public static final int SCRIBBLE_REQUEST_CODE = 31424;
    public static final String CROP_AVATAR = "crop_avatar";
    public static final String STORY_MODE = "story_mode";
    /** Background-picker editor mode — hides HD/attach/send and shows
     *  Confirm as the only finalizer. Result Intent carries the edited
     *  image URI back to the caller, which then saves it as the chat's
     *  custom background. */
    public static final String BACKGROUND_MODE = "background_mode";
    /** UUID of the chat this editor was launched from, so the view-once
     *  toggle can run a live Feature Guard query against its participants. */
    public static final String EXTRA_CONVERSATION_UUID = "conversation_uuid";
    ImageEditorFragment imageEditorFragment;

    private XmppConnectionService xmppConnectionService;
    private boolean serviceBound = false;
    // A view-once query requested before the service bound (rare race) — run once.
    private Runnable pendingQuery;

    private final ServiceConnection serviceConnection =
            new ServiceConnection() {
                @Override
                public void onServiceConnected(final ComponentName name, final IBinder service) {
                    xmppConnectionService = ((XmppConnectionBinder) service).getService();
                    serviceBound = true;
                    if (pendingQuery != null) {
                        final Runnable r = pendingQuery;
                        pendingQuery = null;
                        r.run();
                    }
                }

                @Override
                public void onServiceDisconnected(final ComponentName name) {
                    xmppConnectionService = null;
                    serviceBound = false;
                }
            };

    @Override
    protected void onStart() {
        super.onStart();
        bindService(
                new Intent(this, XmppConnectionService.class),
                serviceConnection,
                Context.BIND_AUTO_CREATE);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (serviceBound) {
            unbindService(serviceConnection);
            serviceBound = false;
        }
    }

    /** Live Feature Guard query for the view-once toggle. Callback runs on the
     *  main thread. FAILED if there's no chat context or the service never binds. */
    public void queryViewOnceSupport(final DeviceFeaturesManager.QueryCallback callback) {
        final String uuid = getIntent().getStringExtra(EXTRA_CONVERSATION_UUID);
        if (uuid == null) {
            callback.onResult(
                    new DeviceFeaturesManager.QueryResult(
                            DeviceFeaturesManager.QueryState.FAILED, java.util.List.of()));
            return;
        }
        if (xmppConnectionService != null) {
            xmppConnectionService.queryFeatureSupport(
                    uuid, DeviceFeaturesManager.FEATURE_VIEW_ONCE_MEDIA, callback);
        } else {
            pendingQuery =
                    () ->
                            xmppConnectionService.queryFeatureSupport(
                                    uuid,
                                    DeviceFeaturesManager.FEATURE_VIEW_ONCE_MEDIA,
                                    callback);
        }
    }

    /** Group member display names for the given unsupported real JIDs (for the
     *  view-once "who won't see this" dialog). Empty when not bound / not a group. */
    public java.util.List<String> resolveGroupNames(
            final java.util.List<eu.siacs.conversations.xmpp.Jid> jids) {
        final String uuid = getIntent().getStringExtra(EXTRA_CONVERSATION_UUID);
        if (uuid == null || xmppConnectionService == null) return java.util.List.of();
        return xmppConnectionService.groupMemberNames(uuid, jids);
    }

    @Override
    public boolean dispatchKeyEvent(final android.view.KeyEvent event) {
        if (imageEditorFragment != null
                && imageEditorFragment.isVisible()
                && imageEditorFragment.handleKeyShortcut(event)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    /** Handle Back via the dispatcher so it works under predictive back /
     *  OnBackInvokedCallback, where the legacy {@code onBackPressed()} override
     *  is bypassed (the activity would otherwise finish with a bare CANCELED,
     *  dropping the camera-session flag and never re-opening the camera). */
    private void handleBack() {
        final boolean fragReady = imageEditorFragment != null && imageEditorFragment.isVisible();
        if (fragReady) {
            // onClose() forwards the camera-session flag and finishes.
            imageEditorFragment.onClose();
            return;
        }
        final Intent result = new Intent();
        if (getIntent().getBooleanExtra(
                eu.siacs.conversations.ui.ConversationFragment.EXTRA_FROM_CAMERA_SESSION, false)) {
            result.putExtra(
                    eu.siacs.conversations.ui.ConversationFragment.EXTRA_FROM_CAMERA_SESSION, true);
        }
        setResult(RESULT_CANCELED, result);
        finish();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        setContentView(R.layout.scribble_activity);
        boolean cropAvatar = getIntent().getBooleanExtra(CROP_AVATAR, false);
        boolean storyMode = getIntent().getBooleanExtra(STORY_MODE, false);
        boolean editOnly = getIntent().getBooleanExtra("edit_only", false);
        boolean backgroundMode = getIntent().getBooleanExtra(BACKGROUND_MODE, false);

        if (savedInstanceState == null) {
            imageEditorFragment = ImageEditorFragment.newInstance(
                    getIntent().getData(), cropAvatar, storyMode, editOnly, backgroundMode);
            getSupportFragmentManager()
                    .beginTransaction()
                    .replace(R.id.scribble_container, imageEditorFragment)
                    .commit();
        } else {
            final Fragment existing =
                    getSupportFragmentManager().findFragmentById(R.id.scribble_container);
            if (existing instanceof ImageEditorFragment f) {
                imageEditorFragment = f;
            }
        }

        getOnBackPressedDispatcher().addCallback(this,
                new androidx.activity.OnBackPressedCallback(true) {
                    @Override
                    public void handleOnBackPressed() {
                        handleBack();
                    }
                });
    }
}
