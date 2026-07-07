package eu.siacs.conversations.ui;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.OrientationEventListener;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.otaliastudios.transcoder.Transcoder;
import com.otaliastudios.transcoder.TranscoderListener;
import com.otaliastudios.transcoder.source.TrimDataSource;
import com.otaliastudios.transcoder.source.UriDataSource;
import com.otaliastudios.transcoder.strategy.PassThroughTrackStrategy;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.Future;

import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.imageeditor.ColorableRenderer;
import eu.siacs.conversations.imageeditor.ImageEditorView;
import eu.siacs.conversations.imageeditor.RendererContext;
import eu.siacs.conversations.imageeditor.model.EditorElement;
import eu.siacs.conversations.imageeditor.model.EditorModel;
import eu.siacs.conversations.imageeditor.renderers.InverseFillRenderer;
import eu.siacs.conversations.imageeditor.renderers.MultiLineTextRenderer;
import eu.siacs.conversations.imageeditor.renderers.TransparentRenderer;
import eu.siacs.conversations.scribbles.widget.VerticalSlideColorPicker;
import eu.siacs.conversations.ui.widget.VideoTrimView;
import eu.siacs.conversations.utils.TranscoderStrategies;

public class VideoEditorActivity extends AppCompatActivity {

    public static final int VIDEO_EDITOR_REQUEST_CODE = 31426;
    public static final String EXTRA_STORY_MODE = "story_mode";
    public static final String EXTRA_VIEW_ONCE = "view_once";
    public static final String EXTRA_VIEW_ONCE_ALLOWED = "view_once_allowed";
    /** Whether the chat is a group, so the "no support" toast reads correctly. */
    public static final String EXTRA_VIEW_ONCE_IS_GROUP = "view_once_is_group";
    /** UUID of the chat, for the live Feature Guard query on the view-once toggle. */
    public static final String EXTRA_CONVERSATION_UUID = "conversation_uuid";

    private Uri videoUri;
    private boolean storyMode;
    private boolean sendDirectly;
    private boolean viewOnce = false;
    private boolean viewOnceAllowed = false;
    private boolean viewOnceIsGroup = false;
    private boolean featureGuardOn = true;
    private boolean viewOnceQuerying = false;

    private eu.siacs.conversations.services.XmppConnectionService xmppConnectionService;
    private boolean serviceBound = false;
    private Runnable pendingQuery;

    private final android.content.ServiceConnection serviceConnection =
            new android.content.ServiceConnection() {
                @Override
                public void onServiceConnected(
                        final android.content.ComponentName name, final android.os.IBinder service) {
                    xmppConnectionService =
                            ((eu.siacs.conversations.services.XmppConnectionService
                                            .XmppConnectionBinder)
                                            service)
                                    .getService();
                    serviceBound = true;
                    if (pendingQuery != null) {
                        final Runnable r = pendingQuery;
                        pendingQuery = null;
                        r.run();
                    }
                }

                @Override
                public void onServiceDisconnected(final android.content.ComponentName name) {
                    xmppConnectionService = null;
                    serviceBound = false;
                }
            };
    private MediaPlayer mediaPlayer;
    private TextureView textureView;
    private ImageEditorView editorOverlay;
    private ImageView playPauseIndicator;
    private VideoTrimView trimView;
    private TextView durationLabel;
    private TextView sizeLabel;
    private TextView btnResolution;
    private ImageView btnMute;
    private ImageView btnViewOnce;
    private VerticalSlideColorPicker colorPicker;
    private View colorPickerGroup;
    private androidx.recyclerview.widget.RecyclerView colorPaletteView;
    private eu.siacs.conversations.scribbles.widget.ColorPaletteAdapter colorPaletteAdapter;
    private ImageView btnSave;
    private ImageView btnSend;
    private ImageView btnConfirm;
    private View toolsGroup;
    private View bottomControls;
    private FrameLayout processingOverlay;
    private ProgressBar processingProgress;

    private ImageView btnText;
    private ImageView btnDraw;
    private ImageView btnHighlight;
    private ImageView btnEraser;
    private ImageView btnUndo;
    private ImageView btnDelete;
    private ImageView btnClose;

    private View thicknessSelector;
    private View thicknessSmall;
    private View thicknessMedium;
    private View thicknessLarge;
    private View thicknessXLarge;

    /** Mirrors ImageEditorHud's level / multiplier scheme so the two editors feel the same. */
    private static final int THICKNESS_LEVEL_SMALL = 1;
    private static final int THICKNESS_LEVEL_MEDIUM = 2;
    private static final int THICKNESS_LEVEL_LARGE = 3;
    private static final int THICKNESS_LEVEL_XLARGE = 4;
    private int thicknessLevel = THICKNESS_LEVEL_MEDIUM;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean isPlaying;
    private boolean isMuted;
    private long totalDurationMs;
    private long trimStartMs;
    private long trimEndMs;
    private long originalFileSize;
    private int originalWidth;
    private int originalHeight;

    private enum ResolutionMode { ORIGINAL, RES_480P, RES_720P, RES_1080P }
    private ResolutionMode resolutionMode = ResolutionMode.ORIGINAL;
    private String defaultCompression;
    private boolean userMadeChanges;
    private boolean userMadeAnnotations;
    private boolean isFrontCamera;

    private void markUserChange() {
        userMadeChanges = true;
        if (resolutionMode == ResolutionMode.ORIGINAL) {
            resolutionMode = ResolutionMode.RES_1080P;
            updateResolutionLabel();
            updateEstimatedSize();
        }
    }

    private enum AnnotationMode { NONE, TEXT, DRAW, HIGHLIGHT, ERASE }
    private AnnotationMode annotationMode = AnnotationMode.NONE;

    @Nullable private EditorElement currentSelection;
    private Future<Void> transcoderFuture;
    private VideoOverlayProcessor overlayProcessor;
    private boolean hasAnnotations;
    // Latest value reported by the editor's undo/redo listener. Cached so
    // exitAnnotationMode can restore the btnUndo visibility immediately —
    // while TEXT mode is active the listener intentionally doesn't touch
    // the button, and without this cache the button would stay invisible
    // until the next stack change.
    private boolean lastUndoAvail;

    private final Runnable playheadUpdater = new Runnable() {
        @Override
        public void run() {
            if (mediaPlayer != null && isPlaying) {
                try {
                    int pos = mediaPlayer.getCurrentPosition();
                    trimView.setPlayheadPosition(pos);
                    if (pos >= trimEndMs) {
                        mediaPlayer.pause();
                        isPlaying = false;
                        playPauseIndicator.setImageResource(R.drawable.ic_play_arrow_24dp);
                        playPauseIndicator.setVisibility(View.VISIBLE);
                        mediaPlayer.seekTo(trimStartMs, MediaPlayer.SEEK_CLOSEST);
                    } else {
                        handler.postDelayed(this, 100);
                    }
                } catch (IllegalStateException ignored) {}
            }
        }
    };

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().getDecorView().setSystemUiVisibility(
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        setContentView(R.layout.activity_video_editor);

        videoUri = getIntent().getData();
        if (videoUri == null) {
            finish();
            return;
        }
        isFrontCamera = getIntent().getBooleanExtra(CameraActivity.EXTRA_FRONT_CAMERA, false);

        bindViews();
        applySystemBarInsets();
        setupVideoMetadata();
        setupEditor();
        setupControls();
        setupTrimView();
        setupOrientationListener();
        adjustToolsForOrientation(getResources().getConfiguration().orientation);
        // The editor is driven by touch + hardware-key shortcuts; no view should
        // auto-grab focus. Otherwise, once a key press leaves touch mode (or the
        // editor is launched from a key-triggered camera capture, already in
        // non-touch mode), the hidden text-entry field takes focus and the IME
        // swallows every subsequent key before dispatchKeyEvent sees it.
        // Focus is re-enabled only while a text annotation is being edited.
        setEditorFocusBlocked(true);

        getOnBackPressedDispatcher().addCallback(this,
                new androidx.activity.OnBackPressedCallback(true) {
                    @Override
                    public void handleOnBackPressed() {
                        handleBack();
                    }
                });
    }

    /** Toggle whether any descendant may take focus. Blocked = no IME, so
     *  hardware keys flow to {@link #dispatchKeyEvent}; unblocked only for
     *  text-annotation editing. */
    private void setEditorFocusBlocked(final boolean blocked) {
        final View root = findViewById(android.R.id.content);
        if (root instanceof android.view.ViewGroup vg) {
            vg.setDescendantFocusability(blocked
                    ? android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    : android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS);
            if (blocked) {
                final View focused = getCurrentFocus();
                if (focused != null) focused.clearFocus();
            }
        }
    }

    private void setupOrientationListener() {
        // Activity handles rotation via fullSensor — no manual button rotation needed
    }

    @Override
    public void onConfigurationChanged(@NonNull android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        adjustToolsForOrientation(newConfig.orientation);
        // Re-fit video to new screen dimensions
        if (mediaPlayer != null) {
            textureView.post(() -> adjustVideoViewSize(
                    mediaPlayer.getVideoWidth(), mediaPlayer.getVideoHeight()));
        }
    }

    private void adjustToolsForOrientation(int orientation) {
        if (toolsGroup == null) return;
        final View topBar = findViewById(R.id.top_bar);
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) toolsGroup.getLayoutParams();
        if (orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            params.gravity = android.view.Gravity.START | android.view.Gravity.TOP;
            topBar.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override
                public void onLayoutChange(View v, int l, int t, int r, int b,
                        int ol, int ot, int or2, int ob) {
                    params.topMargin = b;
                    toolsGroup.setLayoutParams(params);
                    topBar.removeOnLayoutChangeListener(this);
                }
            });
        } else {
            params.gravity = android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL;
            params.topMargin = 0;
        }
        toolsGroup.setLayoutParams(params);
    }

    private void bindViews() {
        textureView = findViewById(R.id.video_texture);
        editorOverlay = findViewById(R.id.video_editor_overlay);
        // Annotations overlay is single-finger only: block pinch-zoom and pan
        // so the user can't accidentally scale the drawing canvas while
        // sketching on the video.
        editorOverlay.setToolActive(true);
        playPauseIndicator = findViewById(R.id.play_pause_indicator);
        trimView = findViewById(R.id.video_trim_view);
        durationLabel = findViewById(R.id.duration_label);
        sizeLabel = findViewById(R.id.size_label);
        btnResolution = findViewById(R.id.btn_resolution);
        btnMute = findViewById(R.id.btn_mute);
        btnViewOnce = findViewById(R.id.btn_view_once);
        colorPicker = findViewById(R.id.video_color_picker);
        colorPickerGroup = findViewById(R.id.color_picker_group);
        colorPaletteView = findViewById(R.id.video_color_palette);
        thicknessSelector = findViewById(R.id.video_thickness_selector);
        thicknessSmall = findViewById(R.id.video_thickness_small);
        thicknessMedium = findViewById(R.id.video_thickness_medium);
        thicknessLarge = findViewById(R.id.video_thickness_large);
        thicknessXLarge = findViewById(R.id.video_thickness_xlarge);
        thicknessSmall.setOnClickListener(v -> setThicknessLevel(THICKNESS_LEVEL_SMALL));
        thicknessMedium.setOnClickListener(v -> setThicknessLevel(THICKNESS_LEVEL_MEDIUM));
        thicknessLarge.setOnClickListener(v -> setThicknessLevel(THICKNESS_LEVEL_LARGE));
        thicknessXLarge.setOnClickListener(v -> setThicknessLevel(THICKNESS_LEVEL_XLARGE));
        updateThicknessHighlight();
        btnSave = findViewById(R.id.btn_save);
        btnSend = findViewById(R.id.btn_send);
        btnConfirm = findViewById(R.id.btn_confirm);
        btnConfirm.setVisibility(View.GONE);
        storyMode = getIntent().getBooleanExtra(EXTRA_STORY_MODE, false);
        if (storyMode) {
            btnSave.setVisibility(View.GONE);
            // Stories have their own view-once mechanism; hide the chat
            // view-once toggle in story mode.
            if (btnViewOnce != null) btnViewOnce.setVisibility(View.GONE);
        }
        toolsGroup = findViewById(R.id.tools_group);
        bottomControls = findViewById(R.id.bottom_controls);
        processingOverlay = findViewById(R.id.processing_overlay);
        processingProgress = findViewById(R.id.processing_progress);
        btnText = findViewById(R.id.btn_text);
        btnDraw = findViewById(R.id.btn_draw);
        btnHighlight = findViewById(R.id.btn_highlight);
        btnEraser = findViewById(R.id.btn_eraser);
        btnUndo = findViewById(R.id.btn_undo);
        btnDelete = findViewById(R.id.btn_delete);

        btnClose = findViewById(R.id.btn_close);
        btnClose.setOnClickListener(v -> {
            if (annotationMode != AnnotationMode.NONE) {
                exitAnnotationMode();
            } else {
                setResult(RESULT_CANCELED, buildUserCancelResult());
                finish();
            }
        });
    }

    private void applySystemBarInsets() {
        final View topBar = findViewById(R.id.top_bar);
        final int topBarOrigPaddingTop = topBar.getPaddingTop();
        final int topBarOrigPaddingLeft = topBar.getPaddingLeft();
        final int topBarOrigPaddingRight = topBar.getPaddingRight();
        final int bottomOrigPaddingBottom = bottomControls.getPaddingBottom();
        final int bottomOrigPaddingLeft = bottomControls.getPaddingLeft();
        final int bottomOrigPaddingRight = bottomControls.getPaddingRight();
        final int colorGroupOrigPaddingTop = colorPickerGroup.getPaddingTop();
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(
                getWindow().getDecorView(), (v, windowInsets) -> {
            var insets = windowInsets.getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars());
            topBar.setPadding(
                    topBarOrigPaddingLeft + insets.left,
                    topBarOrigPaddingTop + insets.top,
                    topBarOrigPaddingRight + insets.right,
                    topBar.getPaddingBottom());
            bottomControls.setPadding(
                    bottomOrigPaddingLeft + insets.left,
                    bottomControls.getPaddingTop(),
                    bottomOrigPaddingRight + insets.right,
                    bottomOrigPaddingBottom + insets.bottom);
            // The color picker's marginTop (80dp) is measured from the
            // group's content top, mirroring the photo editor where the
            // picker sits 80dp below the status-bar inset. Apply the
            // status-bar inset as top padding on the group so the picker
            // ends up at the same Y as the photo editor's picker.
            colorPickerGroup.setPadding(
                    colorPickerGroup.getPaddingLeft(),
                    colorGroupOrigPaddingTop + insets.top,
                    colorPickerGroup.getPaddingRight(),
                    colorPickerGroup.getPaddingBottom());
            return windowInsets;
        });
    }

    private void setupVideoMetadata() {
        try (MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
            retriever.setDataSource(this, videoUri);
            String durationStr = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION);
            totalDurationMs = durationStr != null ? Long.parseLong(durationStr) : 0;
            String widthStr = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            String heightStr = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            originalWidth = widthStr != null ? Integer.parseInt(widthStr) : 0;
            originalHeight = heightStr != null ? Integer.parseInt(heightStr) : 0;

            int rotation = 0;
            String rotStr = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            if (rotStr != null) rotation = Integer.parseInt(rotStr);
            if (rotation == 90 || rotation == 270) {
                int temp = originalWidth;
                originalWidth = originalHeight;
                originalHeight = temp;
            }
        } catch (Exception e) {
            Log.e(Config.LOGTAG, "Failed to retrieve video metadata", e);
        }

        originalFileSize = getFileSize(videoUri);
        trimStartMs = 0;
        trimEndMs = totalDurationMs;

        AppSettings appSettings = new AppSettings(this);
        defaultCompression = appSettings.getVideoCompression();
        if ("1080".equals(defaultCompression)) {
            resolutionMode = ResolutionMode.RES_1080P;
        } else if ("720".equals(defaultCompression)) {
            resolutionMode = ResolutionMode.RES_720P;
        } else if ("480".equals(defaultCompression)) {
            resolutionMode = ResolutionMode.RES_480P;
        } else {
            resolutionMode = ResolutionMode.ORIGINAL;
        }
    }

    private long getFileSize(Uri uri) {
        try (android.database.Cursor cursor =
                     getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE);
                if (idx >= 0) return cursor.getLong(idx);
            }
        } catch (Exception ignored) {}
        if ("file".equals(uri.getScheme())) {
            File f = new File(uri.getPath());
            if (f.exists()) return f.length();
        }
        return -1;
    }

    private void setupEditor() {
        EditorModel model = new EditorModel();

        // Disable the InverseFillRenderer (blackout layer) that paints black
        // outside the image bounds — it covers the video underneath.
        // This MUST happen before addElement() below, because addElement() captures
        // the "unchanged" baseline for isChanged(). If we modify flags after that
        // capture, isChanged() would always return true, causing Original mode
        // to needlessly re-encode the video.
        model.getRoot().forAllInTree(element -> {
            if (element.getRenderer() instanceof InverseFillRenderer) {
                element.getFlags().setVisible(false).persist();
            }
        });

        // Add a transparent placeholder as the "main image" so that annotations
        // added via addElementCentered are properly positioned as children of it.
        EditorElement transparentBg = new EditorElement(
                new TransparentRenderer(originalWidth, originalHeight));
        transparentBg.getFlags().setSelectable(false).persist();
        model.addElement(transparentBg);

        editorOverlay.setModel(model);
        editorOverlay.setDrawingChangedListener(() -> {
            markUserChange();
            userMadeAnnotations = true;
            updateAnnotationState();
        });
        editorOverlay.setUndoRedoStackListener((undoAvail, redoAvail) -> {
            lastUndoAvail = undoAvail;
            if (annotationMode != AnnotationMode.TEXT) {
                btnUndo.setVisibility(undoAvail ? View.VISIBLE : View.INVISIBLE);
            }
        });

        editorOverlay.setTapListener(new ImageEditorView.TapListener() {
            @Override
            public void onEntityDown(@Nullable EditorElement editorElement) {
                // Only forget the current selection here — the active tool
                // stays put. Exiting an annotation mode is explicitly the
                // close-button's job (btnClose at the top-left); auto-exit on
                // a tap that landed off any element used to kick the user
                // out of TEXT mode the moment the first pinch finger landed
                // slightly off the text bounds.
                if (editorElement == null) {
                    currentSelection = null;
                }
            }

            @Override
            public void onEntitySingleTap(@Nullable EditorElement editorElement) {
                if (editorElement != null) {
                    currentSelection = editorElement;
                    if (editorElement.getRenderer() instanceof MultiLineTextRenderer) {
                        enterTextMode();
                        int color = ((ColorableRenderer) editorElement.getRenderer()).getColor();
                        colorPicker.setActiveColor(color, false);
                    }
                } else if (annotationMode == AnnotationMode.NONE) {
                    // No element tapped and not annotating — toggle playback
                    togglePlayback();
                }
            }

            @Override
            public void onEntityDoubleTap(@NonNull EditorElement editorElement) {
                currentSelection = editorElement;
                if (editorElement.getRenderer() instanceof MultiLineTextRenderer) {
                    setEditorFocusBlocked(false); // re-editing existing text needs the IME
                    editorOverlay.startTextEditing(editorElement, false, false);
                }
            }
        });
    }

    private void updateAnnotationState() {
        hasAnnotations = editorOverlay.getModel().isChanged();
        refreshUniqueColors();
    }

    private void refreshUniqueColors() {
        if (colorPaletteAdapter != null) {
            java.util.Set<Integer> colors = editorOverlay.getModel().getUniqueColorsIgnoringAlpha();
            colors.remove(0xFFFFFFFF); // skip default white
            colorPaletteAdapter.setColors(colors);
        }
    }

    private void setupControls() {
        // Play/pause — indicator is non-interactive, play/pause handled via overlay tap listener

        // Mirror TextureView for front camera videos
        if (isFrontCamera) {
            textureView.setScaleX(-1f);
        }

        // Texture view setup
        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(@NonNull SurfaceTexture st, int w, int h) {
                initializeMediaPlayer(new Surface(st));
            }

            @Override
            public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture st, int w, int h) {}

            @Override
            public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture st) {
                releaseMediaPlayer();
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(@NonNull SurfaceTexture st) {}
        });

        // Tool buttons
        btnText.setOnClickListener(v -> {
            if (annotationMode == AnnotationMode.TEXT) {
                exitAnnotationMode();
            } else {
                enterTextMode();
                addText();
            }
        });
        btnDraw.setOnClickListener(v -> {
            if (annotationMode == AnnotationMode.DRAW) {
                exitAnnotationMode();
            } else {
                enterDrawMode();
            }
        });
        btnHighlight.setOnClickListener(v -> {
            if (annotationMode == AnnotationMode.HIGHLIGHT) {
                exitAnnotationMode();
            } else {
                enterHighlightMode();
            }
        });
        btnEraser.setOnClickListener(v -> {
            if (annotationMode == AnnotationMode.ERASE) {
                exitAnnotationMode();
            } else {
                enterEraserMode();
            }
        });
        btnDelete.setOnClickListener(v -> {
            if (currentSelection != null) {
                editorOverlay.getModel().pushUndoPoint();
                editorOverlay.getModel().delete(currentSelection);
                currentSelection = null;
                updateAnnotationState();
            }
            exitAnnotationMode();
        });
        btnUndo.setOnClickListener(v -> {
            editorOverlay.getModel().undo();
            updateAnnotationState();
        });

        // Mute toggle
        btnMute.setOnClickListener(v -> {
            markUserChange();
            isMuted = !isMuted;
            btnMute.setImageResource(isMuted ?
                    R.drawable.ic_volume_off_24dp : R.drawable.ic_volume_up_24dp);
            if (mediaPlayer != null) {
                mediaPlayer.setVolume(isMuted ? 0 : 1, isMuted ? 0 : 1);
            }
            updateEstimatedSize();
        });

        // View-once toggle — turns on one-time-view mode (OMEMO chats only).
        // Enabling fetches feature support live (see onViewOnceTapped).
        if (btnViewOnce != null) {
            viewOnceAllowed = getIntent().getBooleanExtra(EXTRA_VIEW_ONCE_ALLOWED, false);
            viewOnceIsGroup = getIntent().getBooleanExtra(EXTRA_VIEW_ONCE_IS_GROUP, false);
            featureGuardOn = getIntent().getBooleanExtra(
                    eu.siacs.conversations.scribbles.ImageEditorFragment.EXTRA_FEATURE_GUARD, true);
            updateViewOnceLabel();
            btnViewOnce.setOnClickListener(v -> onViewOnceTapped());
        }

        // Resolution toggle — ORIGINAL is only the initial state (when preference
        // is "uncompressed"). Once the user taps, they cycle 480→720→1080→480.
        updateResolutionLabel();
        btnResolution.setOnClickListener(v -> {
            // If still on ORIGINAL, markUserChange() switches to 1080p.
            // Then we cycle from there on subsequent taps.
            if (resolutionMode == ResolutionMode.ORIGINAL) {
                markUserChange();
            } else {
                switch (resolutionMode) {
                    case RES_480P -> resolutionMode = ResolutionMode.RES_720P;
                    case RES_720P -> resolutionMode = ResolutionMode.RES_1080P;
                    case RES_1080P -> resolutionMode = ResolutionMode.RES_480P;
                    default -> resolutionMode = ResolutionMode.RES_480P;
                }
            }
            updateResolutionLabel();
            updateEstimatedSize();
        });

        // Color picker
        colorPicker.setOnColorChangeListener(color -> {
            if (annotationMode == AnnotationMode.HIGHLIGHT) {
                color = (color & 0x00FFFFFF) | 0x80000000;
            }
            editorOverlay.setDrawingBrushColor(color);
            if (annotationMode == AnnotationMode.TEXT && currentSelection != null
                    && currentSelection.getRenderer() instanceof ColorableRenderer cr) {
                cr.setColor(color);
            }
        });

        // Color palette — shows recently used colors
        colorPaletteAdapter = new eu.siacs.conversations.scribbles.widget.ColorPaletteAdapter();
        colorPaletteAdapter.setEventListener(color -> colorPicker.setActiveColor(color));
        colorPaletteView.setLayoutManager(
                new androidx.recyclerview.widget.LinearLayoutManager(this));
        colorPaletteView.setAdapter(colorPaletteAdapter);

        // Save button — add to attachment area
        btnSave.setOnClickListener(v -> {
            sendDirectly = false;
            processAndFinish();
        });
        // Send button — send directly without going through the attachment area
        final boolean editOnly = getIntent().getBooleanExtra("edit_only", false);
        if (editOnly) {
            btnSend.setVisibility(View.GONE);
        }
        btnSend.setOnClickListener(v -> {
            sendDirectly = true;
            processAndFinish();
        });


        updateDurationLabel();
        updateEstimatedSize();
    }

    private void setupTrimView() {
        trimView.setVideo(videoUri, totalDurationMs);
        trimView.setOnTrimChangeListener((startMs, endMs) -> {
            markUserChange();
            trimStartMs = startMs;
            trimEndMs = endMs;
            if (mediaPlayer != null) {
                try {
                    mediaPlayer.seekTo(trimStartMs, MediaPlayer.SEEK_CLOSEST);
                } catch (IllegalStateException ignored) {}
            }
            updateDurationLabel();
            updateEstimatedSize();
        });
    }

    private void adjustVideoViewSize(int videoWidth, int videoHeight) {
        if (videoWidth <= 0 || videoHeight <= 0) return;

        View parent = (View) textureView.getParent();
        int availW = parent.getWidth();
        int availH = parent.getHeight();
        if (availW == 0 || availH == 0) {
            textureView.post(() -> adjustVideoViewSize(videoWidth, videoHeight));
            return;
        }

        float videoAspect = (float) videoWidth / videoHeight;

        // Fit video inside available space, preserving aspect ratio
        int fitW = availW;
        int fitH = (int) (availW / videoAspect);
        if (fitH > availH) {
            fitH = availH;
            fitW = (int) (availH * videoAspect);
        }

        // Resize both TextureView and overlay to the same exact size
        FrameLayout.LayoutParams videoParams = new FrameLayout.LayoutParams(
                fitW, fitH, android.view.Gravity.CENTER);
        textureView.setLayoutParams(videoParams);

        FrameLayout.LayoutParams overlayParams = new FrameLayout.LayoutParams(
                fitW, fitH, android.view.Gravity.CENTER);
        editorOverlay.setLayoutParams(overlayParams);

        // Match the SurfaceTexture buffer to the video dimensions
        SurfaceTexture st = textureView.getSurfaceTexture();
        if (st != null) {
            st.setDefaultBufferSize(videoWidth, videoHeight);
        }
    }

    private void initializeMediaPlayer(Surface surface) {
        releaseMediaPlayer();
        try {
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setDataSource(this, videoUri);
            mediaPlayer.setSurface(surface);
            mediaPlayer.setOnVideoSizeChangedListener((mp2, width, height) -> {
                Log.d(Config.LOGTAG, "VideoEditor: onVideoSizeChanged w=" + width + " h=" + height);
                adjustVideoViewSize(width, height);
            });
            mediaPlayer.setOnPreparedListener(mp -> {
                mp.seekTo(trimStartMs, MediaPlayer.SEEK_CLOSEST);
                if (isMuted) mp.setVolume(0, 0);
                Log.d(Config.LOGTAG, "VideoEditor: onPrepared mpW=" + mp.getVideoWidth()
                        + " mpH=" + mp.getVideoHeight()
                        + " origW=" + originalWidth + " origH=" + originalHeight);
            });
            mediaPlayer.setOnCompletionListener(mp -> {
                isPlaying = false;
                playPauseIndicator.setImageResource(R.drawable.ic_play_arrow_24dp);
                playPauseIndicator.setVisibility(View.VISIBLE);
                mp.seekTo(trimStartMs, MediaPlayer.SEEK_CLOSEST);
            });
            mediaPlayer.prepareAsync();
        } catch (IOException e) {
            Log.e(Config.LOGTAG, "Failed to initialize media player", e);
        }
    }

    private void releaseMediaPlayer() {
        handler.removeCallbacks(playheadUpdater);
        if (mediaPlayer != null) {
            try {
                mediaPlayer.release();
            } catch (Exception ignored) {}
            mediaPlayer = null;
        }
    }

    private void togglePlayback() {
        if (mediaPlayer == null) return;
        if (isPlaying) {
            mediaPlayer.pause();
            isPlaying = false;
            playPauseIndicator.setImageResource(R.drawable.ic_play_arrow_24dp);
            playPauseIndicator.setVisibility(View.VISIBLE);
            handler.removeCallbacks(playheadUpdater);
        } else {
            int pos = mediaPlayer.getCurrentPosition();
            if (pos < trimStartMs || pos >= trimEndMs) {
                mediaPlayer.seekTo(trimStartMs, MediaPlayer.SEEK_CLOSEST);
            }
            mediaPlayer.setVolume(isMuted ? 0 : 1, isMuted ? 0 : 1);
            mediaPlayer.start();
            isPlaying = true;
            playPauseIndicator.setImageResource(R.drawable.ic_pause_24dp);
            playPauseIndicator.setVisibility(View.INVISIBLE);
            handler.post(playheadUpdater);
        }
    }

    private void enterTextMode() {
        annotationMode = AnnotationMode.TEXT;
        setEditorFocusBlocked(false); // text editing needs the IME
        colorPickerGroup.setVisibility(View.VISIBLE);
        colorPicker.setActiveColor(Color.WHITE, false);
        playPauseIndicator.setVisibility(View.GONE);
        showToolModeUI();
        btnDelete.setVisibility(View.VISIBLE);
        btnUndo.setVisibility(View.INVISIBLE);
        editorOverlay.setMode(ImageEditorView.Mode.MoveAndResize);
        editorOverlay.doneTextEditing();
        // One-finger drag and two-finger pinch on the selected element.
        // Both default to off (the canvas owns gestures); enabled together
        // here for TEXT mode and reset together in exitAnnotationMode so
        // other tools (draw/highlight/erase) keep multi-touch blocked.
        editorOverlay.setElementDragAllowed(true);
        editorOverlay.setPinchResizeAllowed(true);
    }

    private void enterDrawMode() {
        annotationMode = AnnotationMode.DRAW;
        setEditorFocusBlocked(true);
        colorPickerGroup.setVisibility(View.VISIBLE);
        colorPicker.setActiveColor(Color.RED, false);
        editorOverlay.setDrawingBrushColor(Color.RED);
        playPauseIndicator.setVisibility(View.GONE);
        showToolModeUI();
        editorOverlay.startDrawing(0.01f * getThicknessMultiplier(), Paint.Cap.ROUND, false);
        if (thicknessSelector != null) thicknessSelector.setVisibility(View.VISIBLE);
    }

    private void enterHighlightMode() {
        annotationMode = AnnotationMode.HIGHLIGHT;
        setEditorFocusBlocked(true);
        colorPickerGroup.setVisibility(View.VISIBLE);
        int highlightColor = (Color.YELLOW & 0x00FFFFFF) | 0x80000000;
        colorPicker.setActiveColor(Color.YELLOW, false);
        editorOverlay.setDrawingBrushColor(highlightColor);
        playPauseIndicator.setVisibility(View.GONE);
        showToolModeUI();
        editorOverlay.startDrawing(0.03f * getThicknessMultiplier(), Paint.Cap.SQUARE, false);
        if (thicknessSelector != null) thicknessSelector.setVisibility(View.VISIBLE);
    }

    private float getThicknessMultiplier() {
        return switch (thicknessLevel) {
            case THICKNESS_LEVEL_SMALL ->
                    eu.siacs.conversations.scribbles.ImageEditorHud.THICKNESS_MULT_SMALL;
            case THICKNESS_LEVEL_LARGE ->
                    eu.siacs.conversations.scribbles.ImageEditorHud.THICKNESS_MULT_LARGE;
            case THICKNESS_LEVEL_XLARGE ->
                    eu.siacs.conversations.scribbles.ImageEditorHud.THICKNESS_MULT_XLARGE;
            default ->
                    eu.siacs.conversations.scribbles.ImageEditorHud.THICKNESS_MULT_MEDIUM;
        };
    }

    private void setThicknessLevel(final int level) {
        if (thicknessLevel == level) return;
        thicknessLevel = level;
        updateThicknessHighlight();
        // Re-apply thickness to whichever brush is currently active so the
        // next stroke uses the new size immediately.
        final float mult = getThicknessMultiplier();
        if (annotationMode == AnnotationMode.DRAW) {
            editorOverlay.setDrawingThickness(0.01f * mult);
        } else if (annotationMode == AnnotationMode.HIGHLIGHT) {
            editorOverlay.setDrawingThickness(0.03f * mult);
        }
    }

    private void updateThicknessHighlight() {
        if (thicknessSmall == null) return;
        thicknessSmall.setSelected(thicknessLevel == THICKNESS_LEVEL_SMALL);
        thicknessMedium.setSelected(thicknessLevel == THICKNESS_LEVEL_MEDIUM);
        thicknessLarge.setSelected(thicknessLevel == THICKNESS_LEVEL_LARGE);
        thicknessXLarge.setSelected(thicknessLevel == THICKNESS_LEVEL_XLARGE);
    }

    private void enterEraserMode() {
        annotationMode = AnnotationMode.ERASE;
        setEditorFocusBlocked(true);
        colorPickerGroup.setVisibility(View.GONE);
        playPauseIndicator.setVisibility(View.GONE);
        showToolModeUI();
        editorOverlay.startDrawing(0.05f, Paint.Cap.ROUND, false, true);
    }

    private void exitAnnotationMode() {
        annotationMode = AnnotationMode.NONE;
        setEditorFocusBlocked(true); // back to shortcut-driven idle
        colorPickerGroup.setVisibility(View.GONE);
        btnDelete.setVisibility(View.GONE);
        if (thicknessSelector != null) thicknessSelector.setVisibility(View.GONE);
        playPauseIndicator.setVisibility(isPlaying ? View.INVISIBLE : View.VISIBLE);
        showIdleModeUI();
        editorOverlay.setMode(ImageEditorView.Mode.MoveAndResize);
        editorOverlay.doneTextEditing();
        editorOverlay.setElementDragAllowed(false);
        editorOverlay.setPinchResizeAllowed(false);
        // Re-apply the latest undo-availability now that the TEXT-mode
        // gate in the listener no longer suppresses it.
        btnUndo.setVisibility(lastUndoAvail ? View.VISIBLE : View.INVISIBLE);
        refreshUniqueColors();
    }

    /** Tool is active: hide tools group, bottom controls, and right-side buttons. */
    private void showToolModeUI() {
        toolsGroup.setVisibility(View.GONE);
        btnSave.setVisibility(View.GONE);
        btnSend.setVisibility(View.GONE);
        if (btnViewOnce != null) btnViewOnce.setVisibility(View.GONE);
        bottomControls.setVisibility(View.GONE);
        btnClose.setImageResource(R.drawable.ic_check_24dp);
    }

    /** No tool active: show tools group, bottom controls, and right-side buttons. */
    private void showIdleModeUI() {
        toolsGroup.setVisibility(View.VISIBLE);
        btnSave.setVisibility(storyMode ? View.GONE : View.VISIBLE);
        btnSend.setVisibility(View.VISIBLE);
        if (btnViewOnce != null) {
            btnViewOnce.setVisibility(storyMode ? View.GONE : View.VISIBLE);
        }
        bottomControls.setVisibility(View.VISIBLE);
        btnClose.setImageResource(R.drawable.ic_close_24dp);
    }

    private void addText() {
        int color = colorPicker.getActiveColor();
        MultiLineTextRenderer renderer = new MultiLineTextRenderer("", color);
        EditorElement element = new EditorElement(renderer, EditorModel.Z_TEXT);
        editorOverlay.getModel().addElementCentered(element, 1);
        editorOverlay.invalidate();
        currentSelection = element;
        editorOverlay.startTextEditing(element, false, true);
    }

    private void updateDurationLabel() {
        long durationMs = trimEndMs - trimStartMs;
        int totalSeconds = (int) (durationMs / 1000);
        int minutes = totalSeconds / 60;
        int seconds = totalSeconds % 60;
        durationLabel.setText(String.format(Locale.US, "%d:%02d", minutes, seconds));
    }

    private void updateResolutionLabel() {
        switch (resolutionMode) {
            case ORIGINAL:
                btnResolution.setText("Original");
                break;
            case RES_480P:
                btnResolution.setText("480p");
                break;
            case RES_720P:
                btnResolution.setText("720p");
                break;
            case RES_1080P:
                btnResolution.setText("1080p");
                break;
        }
    }

    private void updateEstimatedSize() {
        long durationMs = trimEndMs - trimStartMs;
        double durationSec = durationMs / 1000.0;
        double estimatedBytes;

        switch (getEffectiveResolution()) {
            case RES_1080P:
                estimatedBytes = (4_000_000 + 192_000) / 8.0 * durationSec;
                break;
            case RES_720P:
                estimatedBytes = (2_500_000 + 192_000) / 8.0 * durationSec;
                break;
            case RES_480P:
                estimatedBytes = (1_500_000 + 128_000) / 8.0 * durationSec;
                break;
            case ORIGINAL:
                if (originalFileSize > 0 && totalDurationMs > 0) {
                    estimatedBytes = originalFileSize * ((double) durationMs / totalDurationMs);
                } else {
                    estimatedBytes = 0;
                }
                break;
            default:
                estimatedBytes = 0;
                break;
        }

        if (isMuted) {
            double audioBps = getEffectiveResolution() == ResolutionMode.RES_480P
                    ? 128_000.0 / 8 : 192_000.0 / 8;
            estimatedBytes -= audioBps * durationSec;
            if (estimatedBytes < 0) estimatedBytes = 0;
        }

        double mb = estimatedBytes / (1024.0 * 1024.0);
        if (mb > 0) {
            sizeLabel.setText(String.format(Locale.US, "~%.1f MB", mb));
        } else {
            sizeLabel.setText("");
        }
    }

    private ResolutionMode getEffectiveResolution() {
        return resolutionMode;
    }

    private void processAndFinish() {
        boolean resChanged = getEffectiveResolution() != ResolutionMode.ORIGINAL;
        boolean trimmed = trimStartMs > 100 || trimEndMs < (totalDurationMs - 100);
        hasAnnotations = userMadeAnnotations;

        Log.d(Config.LOGTAG, "VideoEditor processAndFinish: trimmed=" + trimmed
                + " isMuted=" + isMuted + " resChanged=" + resChanged
                + " hasAnnotations=" + hasAnnotations + " userMadeChanges=" + userMadeChanges
                + " trimStartMs=" + trimStartMs + " trimEndMs=" + trimEndMs
                + " totalDurationMs=" + totalDurationMs
                + " resolution=" + resolutionMode);

        // Pass through untouched only when resolution is Original (uncompressed)
        // and user made no changes at all
        if (!userMadeChanges && !resChanged) {
            Log.d(Config.LOGTAG, "VideoEditor: passthrough — no changes");
            deliverResult(videoUri);
            return;
        }

        if (!trimmed && !isMuted && !resChanged && !hasAnnotations) {
            Log.d(Config.LOGTAG, "VideoEditor: passthrough — no effective changes");
            deliverResult(videoUri);
            return;
        }

        if (isPlaying) {
            mediaPlayer.pause();
            isPlaying = false;
            handler.removeCallbacks(playheadUpdater);
        }

        processingOverlay.setVisibility(View.VISIBLE);
        processingProgress.setProgress(0);

        boolean needsTranscode = trimmed || isMuted || resChanged;

        if (needsTranscode && hasAnnotations) {
            // Step 1: transcode (downscale), Step 2: overlay at final resolution
            transcodeStep(videoUri, transcodedFile ->
                    overlayStep(Uri.fromFile(transcodedFile), overlaidFile -> {
                        transcodedFile.delete();
                        runOnUiThread(() -> deliverResult(Uri.fromFile(overlaidFile)));
                    }));
        } else if (needsTranscode) {
            // Only transcode
            transcodeStep(videoUri, transcodedFile ->
                    runOnUiThread(() -> deliverResult(Uri.fromFile(transcodedFile))));
        } else {
            // Only overlay (no trim/mute/resolution change)
            overlayStep(videoUri, overlaidFile ->
                    runOnUiThread(() -> deliverResult(Uri.fromFile(overlaidFile))));
        }
    }

    /**
     * Transcode — handles trim, mute, and resolution using the Transcoder library.
     */
    private void transcodeStep(Uri inputUri, java.util.function.Consumer<File> onComplete) {
        File outputFile = new File(getCacheDir(), "transcoded_" + System.currentTimeMillis() + ".mp4");

        try {
            boolean trimmed = trimStartMs > 0 || trimEndMs < totalDurationMs;

            var transcoderBuilder = Transcoder.into(outputFile.getAbsolutePath());
            if (trimmed) {
                long trimFromStartUs = trimStartMs * 1000;
                long trimFromEndUs = Math.max(0, (totalDurationMs - trimEndMs) * 1000);
                Log.d(Config.LOGTAG, "VideoEditor: trimFromStartUs=" + trimFromStartUs
                        + " trimFromEndUs=" + trimFromEndUs);
                transcoderBuilder.addDataSource(new TrimDataSource(
                        new UriDataSource(this, inputUri), trimFromStartUs, trimFromEndUs));
            } else {
                transcoderBuilder.addDataSource(this, inputUri);
            }

            ResolutionMode effective = getEffectiveResolution();
            configureTranscoderStrategies(transcoderBuilder, effective);

            transcoderFuture = transcoderBuilder.setListener(new TranscoderListener() {
                @Override
                public void onTranscodeProgress(double progress) {
                    int pct = hasAnnotations ? (int) (progress * 50) : (int) (progress * 100);
                    runOnUiThread(() -> processingProgress.setProgress(pct));
                }

                @Override
                public void onTranscodeCompleted(int successCode) {
                    if (outputFile.exists() && outputFile.length() > 0) {
                        onComplete.accept(outputFile);
                    } else if (trimmed) {
                        // Trim was requested but transcoder skipped — re-run with passthrough
                        Log.d(Config.LOGTAG, "VideoEditor: transcode skipped but trim needed, retrying with passthrough");
                        outputFile.delete();
                        try {
                            var retryBuilder = Transcoder.into(outputFile.getAbsolutePath());
                            long retryTrimFromStartUs = trimStartMs * 1000;
                            long retryTrimFromEndUs = Math.max(0, (totalDurationMs - trimEndMs) * 1000);
                            retryBuilder.addDataSource(new TrimDataSource(
                                    new UriDataSource(VideoEditorActivity.this, inputUri),
                                    retryTrimFromStartUs, retryTrimFromEndUs));
                            retryBuilder.setVideoTrackStrategy(new PassThroughTrackStrategy());
                            retryBuilder.setAudioTrackStrategy(new PassThroughTrackStrategy());
                            retryBuilder.setListener(new TranscoderListener() {
                                @Override public void onTranscodeProgress(double progress) {
                                    runOnUiThread(() -> processingProgress.setProgress((int) (progress * 100)));
                                }
                                @Override public void onTranscodeCompleted(int sc) {
                                    onComplete.accept(outputFile);
                                }
                                @Override public void onTranscodeCanceled() {
                                    runOnUiThread(() -> processingOverlay.setVisibility(View.GONE));
                                }
                                @Override public void onTranscodeFailed(@NonNull Throwable e) {
                                    Log.e(Config.LOGTAG, "Trim passthrough failed", e);
                                    runOnUiThread(() -> deliverResult(videoUri));
                                }
                            }).transcode();
                        } catch (Exception e) {
                            Log.e(Config.LOGTAG, "Trim retry failed", e);
                            runOnUiThread(() -> deliverResult(videoUri));
                        }
                    } else {
                        Log.d(Config.LOGTAG, "VideoEditor: transcode not needed (successCode=" + successCode + "), using original");
                        outputFile.delete();
                        runOnUiThread(() -> deliverResult(videoUri));
                    }
                }

                @Override
                public void onTranscodeCanceled() {
                    runOnUiThread(() -> {
                        processingOverlay.setVisibility(View.GONE);
                        outputFile.delete();
                    });
                }

                @Override
                public void onTranscodeFailed(@NonNull Throwable exception) {
                    Log.e(Config.LOGTAG, "Transcoding failed", exception);
                    runOnUiThread(() -> {
                        processingOverlay.setVisibility(View.GONE);
                        outputFile.delete();
                        android.widget.Toast.makeText(VideoEditorActivity.this,
                                R.string.processing_video, android.widget.Toast.LENGTH_SHORT).show();
                    });
                }
            }).transcode();
        } catch (Exception e) {
            Log.e(Config.LOGTAG, "Transcoding setup failed", e);
            processingOverlay.setVisibility(View.GONE);
        }
    }

    private void configureTranscoderStrategies(
            com.otaliastudios.transcoder.TranscoderOptions.Builder builder,
            ResolutionMode effective) {
        switch (effective) {
            case RES_1080P:
                builder.setVideoTrackStrategy(TranscoderStrategies.VIDEO_1080P);
                builder.setAudioTrackStrategy(isMuted ?
                        new com.otaliastudios.transcoder.strategy.RemoveTrackStrategy() :
                        TranscoderStrategies.AUDIO_HQ);
                break;
            case RES_720P:
                builder.setVideoTrackStrategy(TranscoderStrategies.VIDEO_720P);
                builder.setAudioTrackStrategy(isMuted ?
                        new com.otaliastudios.transcoder.strategy.RemoveTrackStrategy() :
                        TranscoderStrategies.AUDIO_HQ);
                break;
            case RES_480P:
                builder.setVideoTrackStrategy(TranscoderStrategies.VIDEO_480P);
                builder.setAudioTrackStrategy(isMuted ?
                        new com.otaliastudios.transcoder.strategy.RemoveTrackStrategy() :
                        TranscoderStrategies.AUDIO_MQ);
                break;
            case ORIGINAL:
            default:
                builder.setVideoTrackStrategy(new PassThroughTrackStrategy());
                builder.setAudioTrackStrategy(isMuted ?
                        new com.otaliastudios.transcoder.strategy.RemoveTrackStrategy() :
                        new PassThroughTrackStrategy());
                break;
        }
    }

    /**
     * Overlay — composites annotations onto the video at its native resolution.
     * Reads actual dimensions from the input video so overlay bitmap matches exactly.
     */
    private void overlayStep(Uri inputUri, java.util.function.Consumer<File> onComplete) {
        File outputFile = new File(getCacheDir(), "edited_video_" + System.currentTimeMillis() + ".mp4");
        final boolean needsTranscode = (trimStartMs > 0 || trimEndMs < totalDurationMs)
                || isMuted || getEffectiveResolution() != ResolutionMode.ORIGINAL;

        new Thread(() -> {
            try {
                int outWidth, outHeight;
                try (MediaMetadataRetriever r = new MediaMetadataRetriever()) {
                    r.setDataSource(this, inputUri);
                    outWidth = Integer.parseInt(r.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
                    outHeight = Integer.parseInt(r.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
                    int rotation = 0;
                    String rotStr = r.extractMetadata(
                            MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
                    if (rotStr != null) rotation = Integer.parseInt(rotStr);
                    if (rotation == 90 || rotation == 270) {
                        int tmp = outWidth; outWidth = outHeight; outHeight = tmp;
                    }
                }
                outWidth = (outWidth + 1) & ~1;
                outHeight = (outHeight + 1) & ~1;

                Bitmap overlayBitmap = renderAnnotationOverlay(outWidth, outHeight);

                VideoOverlayProcessor processor = new VideoOverlayProcessor(
                        this, inputUri, outputFile, overlayBitmap,
                        0, Long.MAX_VALUE,
                        outWidth, outHeight, 4_000_000, false,
                        new VideoOverlayProcessor.ProgressListener() {
                            @Override
                            public void onProgress(int percent) {
                                int base = needsTranscode ? 50 : 0;
                                int scaled = base + (percent * (100 - base) / 100);
                                runOnUiThread(() -> processingProgress.setProgress(scaled));
                            }

                            @Override
                            public void onComplete(File file) {
                                overlayBitmap.recycle();
                                onComplete.accept(file);
                            }

                            @Override
                            public void onError(Exception e) {
                                overlayBitmap.recycle();
                                runOnUiThread(() -> {
                                    processingOverlay.setVisibility(View.GONE);
                                    outputFile.delete();
                                });
                            }
                        });

                overlayProcessor = processor;
                processor.process();

            } catch (Exception e) {
                Log.e(Config.LOGTAG, "Video overlay processing failed", e);
                runOnUiThread(() -> processingOverlay.setVisibility(View.GONE));
            }
        }).start();
    }

    private Bitmap renderAnnotationOverlay(int width, int height) {
        EditorModel model = editorOverlay.getModel();
        return model.render(this, new Point(width, height));
    }

    private int[] scaleToMax(int w, int h, int maxDim) {
        int minDim = Math.min(w, h);
        if (minDim <= maxDim) return new int[]{w, h};
        float scale = (float) maxDim / minDim;
        return new int[]{(int) (w * scale), (int) (h * scale)};
    }

    private void updateViewOnceLabel() {
        if (btnViewOnce == null) return;
        // Match the HD pill: grayed (dim white) when off, solid white when on.
        // ImageView.setColorFilter uses SRC_ATOP, which ignores the colour's
        // alpha — so the dim state must come from setImageAlpha, not 0x80….
        btnViewOnce.setColorFilter(0xFFFFFFFF);
        btnViewOnce.setImageAlpha(viewOnce ? 0xFF : 0x80);
    }

    private void deliverResult(Uri outputUri) {
        processingOverlay.setVisibility(View.GONE);
        Intent result = new Intent();
        result.setData(outputUri);
        // Forward edit index if present
        if (getIntent().hasExtra("edit_index")) {
            result.putExtra("edit_index", getIntent().getIntExtra("edit_index", -1));
        }
        if (sendDirectly) {
            result.putExtra("send_directly", true);
        }
        result.putExtra(EXTRA_VIEW_ONCE, viewOnce);
        setResult(RESULT_OK, result);
        finish();
    }

    @Override
    protected void onStart() {
        super.onStart();
        bindService(
                new Intent(this, eu.siacs.conversations.services.XmppConnectionService.class),
                serviceConnection,
                android.content.Context.BIND_AUTO_CREATE);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (serviceBound) {
            unbindService(serviceConnection);
            serviceBound = false;
        }
    }

    /** Live Feature Guard query for the view-once toggle (main-thread callback). */
    private void queryViewOnceSupport(
            final eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.QueryCallback callback) {
        final String uuid = getIntent().getStringExtra(EXTRA_CONVERSATION_UUID);
        if (uuid == null) {
            callback.onResult(
                    new eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.QueryResult(
                            eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.QueryState
                                    .FAILED,
                            java.util.List.of()));
            return;
        }
        final Runnable cancelCompatibilityToast =
                eu.siacs.conversations.ui.util.CompatibilityToast.showAfterDelay(this);
        final eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager.QueryCallback wrapped =
                result -> {
                    cancelCompatibilityToast.run();
                    callback.onResult(result);
                };
        if (xmppConnectionService != null) {
            xmppConnectionService.queryFeatureSupport(
                    uuid,
                    eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager
                            .FEATURE_VIEW_ONCE_MEDIA,
                    wrapped);
        } else {
            pendingQuery =
                    () ->
                            xmppConnectionService.queryFeatureSupport(
                                    uuid,
                                    eu.siacs.conversations.xmpp.manager.DeviceFeaturesManager
                                            .FEATURE_VIEW_ONCE_MEDIA,
                                    wrapped);
        }
    }

    private void onViewOnceTapped() {
        if (viewOnce) {
            viewOnce = false;
            updateViewOnceLabel();
            android.widget.Toast.makeText(
                            this, R.string.view_once_disabled, android.widget.Toast.LENGTH_SHORT)
                    .show();
            return;
        }
        if (!viewOnceAllowed) {
            android.widget.Toast.makeText(
                            this,
                            R.string.view_once_requires_omemo,
                            android.widget.Toast.LENGTH_SHORT)
                    .show();
            return;
        }
        // Guard off → don't verify support; enable with a best-effort warning.
        if (!featureGuardOn) {
            viewOnce = true;
            updateViewOnceLabel();
            android.widget.Toast.makeText(
                            this, R.string.view_once_warning, android.widget.Toast.LENGTH_SHORT)
                    .show();
            return;
        }
        if (viewOnceQuerying) return;
        viewOnceQuerying = true;
        queryViewOnceSupport(
                result -> {
                    viewOnceQuerying = false;
                    if (isFinishing() || isDestroyed()) return;
                    switch (result.state) {
                        case SUPPORTED -> {
                            final java.util.List<String> missing =
                                    (result.unsupported == null || result.unsupported.isEmpty())
                                            ? java.util.List.of()
                                            : resolveGroupNames(result.unsupported);
                            if (missing.isEmpty()) {
                                enableViewOnce();
                            } else {
                                final java.util.List<String> ok =
                                        result.supported == null
                                                ? java.util.List.of()
                                                : resolveGroupNames(result.supported);
                                final androidx.appcompat.app.AlertDialog dialog =
                                        new com.google.android.material.dialog
                                                        .MaterialAlertDialogBuilder(this)
                                                .setTitle(R.string.feature_compatibility_title)
                                                .setMessage(
                                                        eu.siacs.conversations.utils.UIHelper
                                                                .compatibilityList(
                                                                        this, ok, missing))
                                                .setPositiveButton(
                                                        R.string.proceed,
                                                        (d, w) -> enableViewOnce())
                                                .setNegativeButton(R.string.cancel, null)
                                                .create();
                                dialog.setOnShowListener(d -> {
                                    colorPartialDialogButtons(dialog);
                                    final var pos = dialog.getButton(
                                            android.content.DialogInterface.BUTTON_POSITIVE);
                                    if (pos != null) pos.requestFocus();
                                });
                                dialog.show();
                            }
                        }
                        case UNTRUSTED ->
                                android.widget.Toast.makeText(
                                                this,
                                                R.string.feature_untrusted_present,
                                                android.widget.Toast.LENGTH_SHORT)
                                        .show();
                        case NONE ->
                                android.widget.Toast.makeText(
                                                this,
                                                viewOnceIsGroup
                                                        ? R.string.feature_group_none
                                                        : R.string.feature_unsupported_view_once,
                                                android.widget.Toast.LENGTH_SHORT)
                                        .show();
                        case FAILED ->
                                android.widget.Toast.makeText(
                                                this,
                                                R.string.feature_query_failed,
                                                android.widget.Toast.LENGTH_SHORT)
                                        .show();
                    }
                });
    }

    private void enableViewOnce() {
        viewOnce = true;
        updateViewOnceLabel();
        android.widget.Toast.makeText(
                        this, R.string.view_once_enabled, android.widget.Toast.LENGTH_SHORT)
                .show();
    }

    /** Proceed = green, Try again / Cancel = gray. */
    private void colorPartialDialogButtons(final androidx.appcompat.app.AlertDialog dialog) {
        if (dialog == null) return;
        final int green =
                androidx.core.content.ContextCompat.getColor(this, R.color.md_theme_light_primary);
        final int gray =
                androidx.core.content.ContextCompat.getColor(this, R.color.story_ring_viewed);
        final var pos = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        final var neu = dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL);
        final var neg = dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE);
        if (pos != null) pos.setTextColor(green);
        if (neu != null) neu.setTextColor(gray);
        if (neg != null) neg.setTextColor(gray);
    }

    /** Group member display names for the given unsupported real JIDs. */
    private java.util.List<String> resolveGroupNames(
            final java.util.List<eu.siacs.conversations.xmpp.Jid> jids) {
        final String uuid = getIntent().getStringExtra(EXTRA_CONVERSATION_UUID);
        if (uuid == null || xmppConnectionService == null) return java.util.List.of();
        return xmppConnectionService.groupMemberNames(uuid, jids);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (isPlaying && mediaPlayer != null) {
            mediaPlayer.pause();
            isPlaying = false;
            playPauseIndicator.setImageResource(R.drawable.ic_play_arrow_24dp);
            playPauseIndicator.setVisibility(View.VISIBLE);
            handler.removeCallbacks(playheadUpdater);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(playheadUpdater);
        releaseMediaPlayer();
        if (transcoderFuture != null) {
            transcoderFuture.cancel(true);
        }
        if (overlayProcessor != null) {
            overlayProcessor.cancel();
        }
    }

    /**
     * Hardware-keyboard shortcuts. {@code x} exits the active tool (and is a
     * no-op in the idle editor — it never cancels); the send / attach / HD /
     * one-time shortcuts only
     * apply in the idle editor where those controls are shown. Arrow keys are
     * swallowed so D-pad navigation never moves focus / paints a highlight.
     * While a text annotation is being typed nothing is intercepted (so the
     * keystrokes — including Space/Enter — reach the text field), and arrows
     * stay live for cursor movement. {@code h} cycles the resolution pill (the
     * video analogue of the photo editor's HD toggle).
     */
    @Override
    public boolean dispatchKeyEvent(final android.view.KeyEvent event) {
        final boolean typingText =
                annotationMode == AnnotationMode.TEXT || editorOverlay.isTextEditing();
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                && !typingText
                && processingOverlay.getVisibility() != View.VISIBLE) {
            final int keyCode = event.getKeyCode();
            switch (keyCode) {
                case android.view.KeyEvent.KEYCODE_DPAD_UP:
                case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
                case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
                case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
                    return true; // no focus highlight in the editor
                case android.view.KeyEvent.KEYCODE_X:
                    // 'x' only exits the active tool; it must never cancel the
                    // editor. When idle it's swallowed (no-op) so a stray press
                    // can't discard the edit.
                    if (annotationMode != AnnotationMode.NONE) {
                        clickIfUsable(btnClose);
                    }
                    return true;
            }
            if (annotationMode == AnnotationMode.NONE) {
                switch (keyCode) {
                    case android.view.KeyEvent.KEYCODE_SPACE:
                    case android.view.KeyEvent.KEYCODE_ENTER:
                    case android.view.KeyEvent.KEYCODE_NUMPAD_ENTER:
                    case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
                    case android.view.KeyEvent.KEYCODE_S: // 's' sends, like Space
                        if (clickIfUsable(btnSend)) return true;
                        break;
                    case android.view.KeyEvent.KEYCODE_A:
                        if (clickIfUsable(btnSave)) return true;
                        break;
                    case android.view.KeyEvent.KEYCODE_H:
                        if (clickIfUsable(btnResolution)) return true;
                        break;
                    case android.view.KeyEvent.KEYCODE_O:
                        if (clickIfUsable(btnViewOnce)) return true;
                        break;
                    case android.view.KeyEvent.KEYCODE_M:
                        if (clickIfUsable(btnMute)) return true;
                        break;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean clickIfUsable(final View v) {
        if (v != null && v.getVisibility() == View.VISIBLE && v.isEnabled()) {
            v.performClick();
            return true;
        }
        return false;
    }

    /** Handle Back via the dispatcher so it fires under predictive back /
     *  OnBackInvokedCallback (where the legacy onBackPressed() override is
     *  bypassed and the activity would finish with a bare CANCELED, dropping
     *  the camera-session retake flag). */
    private void handleBack() {
        if (processingOverlay.getVisibility() == View.VISIBLE) {
            if (transcoderFuture != null) transcoderFuture.cancel(true);
            if (overlayProcessor != null) overlayProcessor.cancel();
            processingOverlay.setVisibility(View.GONE);
            return;
        }
        if (annotationMode != AnnotationMode.NONE) {
            exitAnnotationMode();
            return;
        }
        // User-initiated cancel — set the result first so the caller can
        // distinguish this from an OS-pop (which delivers a null Intent).
        setResult(RESULT_CANCELED, buildUserCancelResult());
        finish();
    }

    /** Build the result Intent for a user-initiated cancel, forwarding
     *  {@link ConversationFragment#EXTRA_FROM_CAMERA_SESSION} from the
     *  launch intent if it was set. The caller uses this to decide
     *  whether to re-open the camera for retake. */
    private Intent buildUserCancelResult() {
        final Intent result = new Intent();
        final Intent launching = getIntent();
        if (launching != null
                && launching.getBooleanExtra(
                        ConversationFragment.EXTRA_FROM_CAMERA_SESSION, false)) {
            result.putExtra(ConversationFragment.EXTRA_FROM_CAMERA_SESSION, true);
        }
        return result;
    }
}
