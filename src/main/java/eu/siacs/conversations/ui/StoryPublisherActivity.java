package eu.siacs.conversations.ui;

import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputFilter;
import android.widget.EditText;
import android.widget.Toast;

import com.google.android.material.floatingactionbutton.FloatingActionButton;

import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.StoryItem;
import eu.siacs.conversations.scribbles.ScribbleActivity;
import eu.siacs.conversations.scribbles.widget.VerticalSlideColorPicker;
import eu.siacs.conversations.xmpp.Jid;
import eu.siacs.conversations.xmpp.manager.StoryManager;

public class StoryPublisherActivity extends XmppActivity {

    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_ACCOUNT = "account";
    public static final String EXTRA_ENCRYPTED = "encrypted";
    public static final String EXTRA_VIEW_ONCE = "view_once";
    public static final String EXTRA_AUDIENCE_MODE = "audience_mode";
    public static final String EXTRA_AUDIENCE_JIDS = "audience_jids";
    public static final String MODE_CAPTURE = "capture";
    public static final String MODE_GALLERY = "gallery";
    private static final int REQUEST_IMAGE_EDITOR = 101;
    private static final int REQUEST_VIDEO_EDITOR = 102;
    private static final int REQUEST_PICK_GALLERY = 103;
    private static final int REQUEST_CAMERA = 104;

    private static final long MAX_IMAGE_SIZE = 16 * 1024 * 1024L; // 16 MB
    private static final long MAX_VIDEO_SIZE = 64 * 1024 * 1024L; // 64 MB
    private static final int MAX_TEXT_LENGTH = 700;

    private EditText textInput;
    private VerticalSlideColorPicker colorPicker;
    private android.view.View backgroundView;
    private int currentColor = Color.parseColor("#FF5722");
    private boolean modeHandled = false;
    private boolean lastSourceWasCamera = false;

    @Override
    protected void refreshUiReal() {
    }

    @Override
    protected void onBackendConnected() {
        if (modeHandled) return;
        modeHandled = true;
        final String mode = getIntent().getStringExtra(EXTRA_MODE);
        if (MODE_CAPTURE.equals(mode)) {
            openCamera();
        } else if (MODE_GALLERY.equals(mode)) {
            openGalleryPicker();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final String mode = getIntent().getStringExtra(EXTRA_MODE);
        if (MODE_CAPTURE.equals(mode) || MODE_GALLERY.equals(mode)) {
            setContentView(new android.view.View(this));
        } else {
            setContentView(R.layout.activity_story_publisher);
            textInput = findViewById(R.id.story_text_input);
            colorPicker = findViewById(R.id.story_color_picker);
            backgroundView = findViewById(R.id.story_background);
            final FloatingActionButton sendFab = findViewById(R.id.story_send_fab);

            backgroundView.setBackgroundColor(currentColor);

            if (colorPicker != null) {
                colorPicker.setOnColorChangeListener(selectedColor -> {
                    currentColor = selectedColor;
                    backgroundView.setBackgroundColor(selectedColor);
                });
                colorPicker.setActiveColor(currentColor, false);
            }

            findViewById(R.id.story_close).setOnClickListener(v -> finish());

            textInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MAX_TEXT_LENGTH)});
            textInput.requestFocus();
            textInput.postDelayed(() -> {
                final var imm = (android.view.inputmethod.InputMethodManager)
                        getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(textInput, 0);
            }, 200);
            sendFab.setOnClickListener(v -> publishTextStory());
        }
    }

    private Account getTargetAccount() {
        final String accountJid = getIntent().getStringExtra(EXTRA_ACCOUNT);
        if (accountJid != null && xmppConnectionService != null) {
            final Jid jid = Jid.of(accountJid);
            for (final Account account : xmppConnectionService.getAccounts()) {
                if (account.getJid().asBareJid().equals(jid)) {
                    return account;
                }
            }
        }
        // Fallback to first account
        if (xmppConnectionService != null && !xmppConnectionService.getAccounts().isEmpty()) {
            return xmppConnectionService.getAccounts().get(0);
        }
        return null;
    }

    private void publishTextStory() {
        final String text = textInput.getText().toString().trim();
        if (text.isEmpty()) {
            Toast.makeText(this, "Please enter some text", Toast.LENGTH_SHORT).show();
            return;
        }
        if (text.length() > MAX_TEXT_LENGTH) {
            Toast.makeText(this, getString(R.string.story_text_too_long, MAX_TEXT_LENGTH), Toast.LENGTH_SHORT).show();
            return;
        }
        final Account account = getTargetAccount();
        if (account == null) return;
        try {
            final var connection = account.getXmppConnection();
            if (connection == null) return;
            final var storyManager = connection.getManager(StoryManager.class);
            if (storyManager.isSending()) {
                Toast.makeText(this, R.string.story_sending, Toast.LENGTH_SHORT).show();
                return;
            }
            if (storyManager.isFailed()) {
                storyManager.clearFailed();
            }
            final String colorHex = String.format("#%06X", (0xFFFFFF & currentColor));
            final boolean encrypted = getIntent().getBooleanExtra(EXTRA_ENCRYPTED, false);
            final boolean viewOnce = getIntent().getBooleanExtra(EXTRA_VIEW_ONCE, false);
            final String audMode = getIntent().getStringExtra(EXTRA_AUDIENCE_MODE);
            final java.util.Set<String> audJids = getAudienceJids();
            // Feature Guard already ran at "Next" (StoryShareActivity); the
            // send-time OMEMO filter still enforces per-device support.
            storyManager.publishTextStory(text, colorHex, encrypted, audMode, audJids, viewOnce);
            setResult(RESULT_OK);
            finish();
        } catch (final Exception ignored) {
        }
    }

    private void openCamera() {
        startActivityForResult(new Intent(this, CameraActivity.class), REQUEST_CAMERA);
    }

    private void openGalleryPicker() {
        final Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("image/* video/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(intent, REQUEST_PICK_GALLERY);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            if (requestCode == REQUEST_IMAGE_EDITOR || requestCode == REQUEST_VIDEO_EDITOR) {
                if (lastSourceWasCamera) {
                    openCamera();
                } else {
                    openGalleryPicker();
                }
            } else if (requestCode == REQUEST_CAMERA || requestCode == REQUEST_PICK_GALLERY) {
                finish();
            }
            return;
        }
        switch (requestCode) {
            case REQUEST_CAMERA:
                handleCameraResult(data);
                break;
            case REQUEST_PICK_GALLERY:
                handleGalleryResult(data);
                break;
            case REQUEST_IMAGE_EDITOR:
                final Uri editedImageUri = data.getData();
                if (editedImageUri != null) {
                    final String quality = data.getStringExtra(
                            eu.siacs.conversations.scribbles.ImageEditorFragment.EXTRA_QUALITY_MODE);
                    uploadAndPublish(editedImageUri, StoryItem.TYPE_IMAGE, quality);
                }
                break;
            case REQUEST_VIDEO_EDITOR:
                final Uri editedVideoUri = data.getData();
                if (editedVideoUri != null) {
                    uploadAndPublish(editedVideoUri, StoryItem.TYPE_VIDEO, null);
                }
                break;
        }
    }

    private void handleCameraResult(final Intent data) {
        lastSourceWasCamera = true;
        final String videoUriStr = data.getStringExtra(CameraActivity.EXTRA_VIDEO_URI);
        if (videoUriStr != null) {
            final Uri videoUri = Uri.parse(videoUriStr);
            final Intent videoEdit = new Intent(this, VideoEditorActivity.class);
            videoEdit.setData(videoUri);
            videoEdit.putExtra(VideoEditorActivity.EXTRA_STORY_MODE, true);
            startActivityForResult(videoEdit, REQUEST_VIDEO_EDITOR);
        } else {
            final Uri photoUri = data.getData();
            if (photoUri != null) {
                final Intent imageEdit = new Intent(this, ScribbleActivity.class);
                imageEdit.setData(photoUri);
                imageEdit.putExtra(ScribbleActivity.STORY_MODE, true);
                startActivityForResult(imageEdit, REQUEST_IMAGE_EDITOR);
            }
        }
    }

    private void handleGalleryResult(final Intent data) {
        lastSourceWasCamera = false;
        final Uri uri = data.getData();
        if (uri == null) return;
        final String mimeType = getContentResolver().getType(uri);
        if (mimeType != null && mimeType.startsWith("video/")) {
            final Intent videoEdit = new Intent(this, VideoEditorActivity.class);
            videoEdit.setData(uri);
            videoEdit.putExtra(VideoEditorActivity.EXTRA_STORY_MODE, true);
            startActivityForResult(videoEdit, REQUEST_VIDEO_EDITOR);
        } else if ("image/gif".equals(mimeType)) {
            // Skip editor for GIFs — publish directly
            uploadAndPublish(uri, StoryItem.TYPE_IMAGE, null);
        } else {
            final Intent imageEdit = new Intent(this, ScribbleActivity.class);
            imageEdit.setData(uri);
            imageEdit.putExtra(ScribbleActivity.STORY_MODE, true);
            startActivityForResult(imageEdit, REQUEST_IMAGE_EDITOR);
        }
    }

    private long getFileSize(final Uri uri) {
        try (final var cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                final int sizeIndex = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE);
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    return cursor.getLong(sizeIndex);
                }
            }
        } catch (final Exception ignored) {
        }
        return -1;
    }

    private void uploadAndPublish(final Uri fileUri, final String type, final String qualityMode) {
        final long maxSize = StoryItem.TYPE_VIDEO.equals(type) ? MAX_VIDEO_SIZE : MAX_IMAGE_SIZE;
        final long fileSize = getFileSize(fileUri);
        if (fileSize > maxSize) {
            final long maxMb = maxSize / (1024 * 1024);
            Toast.makeText(this, getString(R.string.story_file_too_large, maxMb), Toast.LENGTH_LONG).show();
            return;
        }
        final Account account = getTargetAccount();
        if (account == null) return;
        try {
            final var connection = account.getXmppConnection();
            if (connection == null) return;
            final var storyManager = connection.getManager(StoryManager.class);
            if (storyManager.isSending()) {
                Toast.makeText(this, R.string.story_sending, Toast.LENGTH_SHORT).show();
                return;
            }
            if (storyManager.isFailed()) {
                storyManager.clearFailed();
            }
            final boolean encrypted = getIntent().getBooleanExtra(EXTRA_ENCRYPTED, false);
            final boolean viewOnce = getIntent().getBooleanExtra(EXTRA_VIEW_ONCE, false);
            final String audMode = getIntent().getStringExtra(EXTRA_AUDIENCE_MODE);
            final java.util.Set<String> audJids = getAudienceJids();
            // Feature Guard already ran at "Next" (StoryShareActivity); the
            // send-time OMEMO filter still enforces per-device support.
            storyManager.publishMediaStory(
                    fileUri, type, encrypted, audMode, audJids, qualityMode, viewOnce);
            setResult(RESULT_OK);
            finish();
        } catch (final Exception ignored) {
        }
    }

    private java.util.Set<String> getAudienceJids() {
        final var list = getIntent().getStringArrayListExtra(EXTRA_AUDIENCE_JIDS);
        return list != null ? new java.util.HashSet<>(list) : null;
    }

}
