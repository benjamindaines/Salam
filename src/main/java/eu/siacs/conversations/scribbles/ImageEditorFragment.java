package eu.siacs.conversations.scribbles;

import static android.app.Activity.RESULT_OK;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

import eu.siacs.conversations.R;
import eu.siacs.conversations.imageeditor.ColorableRenderer;
import eu.siacs.conversations.imageeditor.ImageEditorView;
import eu.siacs.conversations.imageeditor.Renderer;
import eu.siacs.conversations.imageeditor.model.EditorElement;
import eu.siacs.conversations.imageeditor.model.EditorModel;
import eu.siacs.conversations.imageeditor.renderers.MultiLineTextRenderer;
import eu.siacs.conversations.scribbles.widget.VerticalSlideColorPicker;

public final class ImageEditorFragment extends Fragment
        implements ImageEditorHud.EventListener, VerticalSlideColorPicker.OnColorChangeListener {

    private static final String KEY_IMAGE_URI = "image_uri";
    private static final String KEY_CROP_AVATAR = "crop_avatar";
    private static final String KEY_STORY_MODE = "story_mode";

    private Uri imageUri;
    private ImageEditorHud imageEditorHud;
    private ImageEditorView imageEditorView;
    private boolean cropAvatar;
    private boolean storyMode;

    @Nullable private EditorElement currentSelection;
    private EditorModel restoredModel;
    private ImageEditorHud.Mode currentMode = ImageEditorHud.Mode.NONE;

    /** Per-message picture-compression override the user picked via the quality
     *  pill. "standard" / "hd" / "original" (matching the global preference
     *  values). Initialised from the user's setting; toggling cycles between
     *  HD and Standard. Original is only kept in the cycle when it was the
     *  user's chosen default — otherwise it disappears once the user taps. */
    public static final String EXTRA_QUALITY_MODE = "quality_mode";
    public static final String EXTRA_VIEW_ONCE = "view_once";
    /** Whether the chat this editor was launched from supports view-once
     *  (OMEMO + 1:1/private non-anonymous). The toggle stays visible either
     *  way; when not allowed, tapping it explains OMEMO is required. */
    public static final String EXTRA_VIEW_ONCE_ALLOWED = "view_once_allowed";
    /** Whether the chat is a group, so the "no support" toast can read
     *  "No members support this feature" rather than the 1:1 wording. */
    public static final String EXTRA_VIEW_ONCE_IS_GROUP = "view_once_is_group";
    /** Whether Feature Guard is on. Off → don't query support, just enable with a
     *  "not guaranteed on other apps" warning. */
    public static final String EXTRA_FEATURE_GUARD = "feature_guard";
    private String qualityMode = "standard";
    private boolean viewOnce = false;
    private boolean viewOnceAllowed = false;
    private boolean viewOnceIsGroup = false;
    private boolean featureGuardOn = true;
    // Guards against double-taps while a support query is in flight.
    private boolean viewOnceQuerying = false;
    private boolean originalInCycle;
    /** True when the source image is large enough that "HD" actually buys
     *  more resolution than "Standard". Otherwise the toggle is locked at
     *  Standard since HD would just be a same-size re-encode. */
    private boolean hdEligible;

    public static ImageEditorFragment newInstance(@NonNull Uri imageUri, boolean cropAvatar,
            boolean storyMode) {
        return newInstance(imageUri, cropAvatar, storyMode, false, false);
    }

    public static ImageEditorFragment newInstance(@NonNull Uri imageUri, boolean cropAvatar,
            boolean storyMode, boolean editOnly) {
        return newInstance(imageUri, cropAvatar, storyMode, editOnly, false);
    }

    public static ImageEditorFragment newInstance(@NonNull Uri imageUri, boolean cropAvatar,
            boolean storyMode, boolean editOnly, boolean backgroundMode) {
        Bundle args = new Bundle();
        args.putParcelable(KEY_IMAGE_URI, imageUri);
        args.putBoolean(KEY_CROP_AVATAR, cropAvatar);
        args.putBoolean(KEY_STORY_MODE, storyMode);
        args.putBoolean("edit_only", editOnly);
        args.putBoolean("background_mode", backgroundMode);
        ImageEditorFragment fragment = new ImageEditorFragment();
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final Bundle args = getArguments();
        if (args != null) {
            imageUri = args.getParcelable(KEY_IMAGE_URI);
            cropAvatar = args.getBoolean(KEY_CROP_AVATAR, false);
            storyMode = args.getBoolean(KEY_STORY_MODE, false);
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.image_editor_fragment, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        imageEditorHud = view.findViewById(R.id.scribble_hud);
        imageEditorView = view.findViewById(R.id.image_editor_view);

        imageEditorHud.setEventListener(this);
        imageEditorHud.setStoryMode(storyMode);
        final boolean editOnly = getArguments() != null && getArguments().getBoolean("edit_only", false);
        if (editOnly) {
            imageEditorHud.hideSendButton();
        }
        final boolean backgroundMode = getArguments() != null
                && getArguments().getBoolean("background_mode", false);
        if (backgroundMode) {
            // Backgrounds always keep full resolution — short-circuit the
            // HD/Standard pill (which is hidden in this mode anyway) so
            // finishWithResult emits an HD-encoded JPEG.
            qualityMode = "hd";
            imageEditorHud.setBackgroundMode(true);
        } else {
            setupQualityButton();
            setupViewOnceButton();
        }
        imageEditorView.setTapListener(selectionListener);
        imageEditorView.setDrawingChangedListener(this::refreshUniqueColors);
        imageEditorView.setUndoRedoStackListener(this::onUndoRedoAvailabilityChanged);

        EditorModel editorModel = null;

        if (restoredModel != null) {
            editorModel = restoredModel;
            restoredModel = null;
        }

        if (editorModel == null) {
            editorModel = cropAvatar ? EditorModel.createForCircleEditing() : new EditorModel();
            final int maxDim = Math.max(
                    getResources().getDisplayMetrics().widthPixels,
                    getResources().getDisplayMetrics().heightPixels);
            EditorElement image = new EditorElement(
                    new UriGlideRenderer(imageUri, false, maxDim, maxDim));
            image.getFlags().setSelectable(false).persist();
            editorModel.addElement(image);
        }

        imageEditorView.setModel(editorModel);
        refreshUniqueColors();

        // Driven by touch + hardware-key shortcuts; no view should auto-grab
        // focus. Otherwise once a key press leaves touch mode (or the editor is
        // launched from a key-triggered camera capture, already in non-touch
        // mode) the hidden text-entry field takes focus and the IME swallows
        // every subsequent key before ScribbleActivity#dispatchKeyEvent sees it.
        // Re-enabled only while a TEXT annotation is edited (see applyHudModeFlags).
        setFocusBlocked(true);

        if (cropAvatar) {
            imageEditorHud.setMode(ImageEditorHud.Mode.CROP);
        }
    }

    /** Toggle whether any view in the editor may take focus. Blocked = no IME,
     *  so hardware keys reach the activity's dispatchKeyEvent. */
    private void setFocusBlocked(final boolean blocked) {
        final Activity activity = getActivity();
        if (activity == null) return;
        final View root = activity.findViewById(android.R.id.content);
        if (root instanceof ViewGroup vg) {
            vg.setDescendantFocusability(blocked
                    ? ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    : ViewGroup.FOCUS_AFTER_DESCENDANTS);
            if (blocked) {
                final View focused = activity.getCurrentFocus();
                if (focused != null) focused.clearFocus();
            }
        }
    }

    private void setupViewOnceButton() {
        final var btn = imageEditorHud.getViewOnceButton();
        if (btn == null) return;
        final var activity = getActivity();
        viewOnceAllowed = activity != null
                && activity.getIntent().getBooleanExtra(EXTRA_VIEW_ONCE_ALLOWED, false);
        viewOnceIsGroup = activity != null
                && activity.getIntent().getBooleanExtra(EXTRA_VIEW_ONCE_IS_GROUP, false);
        featureGuardOn = activity == null
                || activity.getIntent().getBooleanExtra(EXTRA_FEATURE_GUARD, true);
        updateViewOnceLabel();
        btn.setOnClickListener(v -> onViewOnceTapped());
    }

    private void toast(final int res) {
        if (getContext() == null) return;
        android.widget.Toast.makeText(getContext(), res, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void onViewOnceTapped() {
        // Disabling never queries — just turn it off.
        if (viewOnce) {
            viewOnce = false;
            updateViewOnceLabel();
            toast(R.string.view_once_disabled);
            return;
        }
        // Static gate: OMEMO + 1:1/private required. No fetch needed.
        if (!viewOnceAllowed) {
            toast(R.string.view_once_requires_omemo);
            return;
        }
        // Guard off → don't verify support; enable with a best-effort warning.
        if (!featureGuardOn) {
            viewOnce = true;
            updateViewOnceLabel();
            toast(R.string.view_once_warning);
            return;
        }
        if (viewOnceQuerying) return;
        // Enabling: fetch support live; the toggle stays visually OFF until confirmed.
        viewOnceQuerying = true;
        final var scribble =
                getActivity() instanceof ScribbleActivity ? (ScribbleActivity) getActivity() : null;
        if (scribble == null) {
            viewOnceQuerying = false;
            toast(R.string.feature_query_failed);
            return;
        }
        final Runnable cancelCompatibilityToast =
                eu.siacs.conversations.ui.util.CompatibilityToast.showAfterDelay(requireContext());
        scribble.queryViewOnceSupport(
                result -> {
                    cancelCompatibilityToast.run();
                    viewOnceQuerying = false;
                    if (!isAdded()) return;
                    switch (result.state) {
                        case SUPPORTED -> {
                            // Group with some members lacking support → show the
                            // compatibility list (supported green, others gray)
                            // and require "Proceed" before turning it on.
                            final java.util.List<String> missing =
                                    (result.unsupported == null || result.unsupported.isEmpty())
                                            ? java.util.List.of()
                                            : scribble.resolveGroupNames(result.unsupported);
                            if (missing.isEmpty()) {
                                enableViewOnce();
                            } else {
                                final java.util.List<String> ok =
                                        result.supported == null
                                                ? java.util.List.of()
                                                : scribble.resolveGroupNames(result.supported);
                                final androidx.appcompat.app.AlertDialog dialog =
                                        new com.google.android.material.dialog
                                                        .MaterialAlertDialogBuilder(requireContext())
                                                .setTitle(R.string.feature_compatibility_title)
                                                .setMessage(
                                                        eu.siacs.conversations.utils.UIHelper
                                                                .compatibilityList(
                                                                        requireContext(), ok, missing))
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
                        case UNTRUSTED -> toast(R.string.feature_untrusted_present);
                        case NONE ->
                                toast(
                                        viewOnceIsGroup
                                                ? R.string.feature_group_none
                                                : R.string.feature_unsupported_view_once);
                        case FAILED -> toast(R.string.feature_query_failed);
                    }
                });
    }

    private void enableViewOnce() {
        viewOnce = true;
        updateViewOnceLabel();
        toast(R.string.view_once_enabled);
    }

    /** Proceed = green, Try again / Cancel = gray. */
    private void colorPartialDialogButtons(final androidx.appcompat.app.AlertDialog dialog) {
        if (dialog == null || getContext() == null) return;
        final int green =
                androidx.core.content.ContextCompat.getColor(
                        requireContext(), R.color.md_theme_light_primary);
        final int gray =
                androidx.core.content.ContextCompat.getColor(
                        requireContext(), R.color.story_ring_viewed);
        final var pos = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
        final var neu = dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL);
        final var neg = dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE);
        if (pos != null) pos.setTextColor(green);
        if (neu != null) neu.setTextColor(gray);
        if (neg != null) neg.setTextColor(gray);
    }

    private void updateViewOnceLabel() {
        final var btn = imageEditorHud.getViewOnceButton();
        if (btn == null) return;
        // Match the HD pill: grayed (dim white) when off, solid white when on.
        // ImageView.setColorFilter uses SRC_ATOP, which ignores the colour's
        // alpha — so the dim state must come from setImageAlpha, not 0x80….
        btn.setColorFilter(0xFFFFFFFF);
        btn.setImageAlpha(viewOnce ? 0xFF : 0x80);
    }

    private void setupQualityButton() {
        final var btn = imageEditorHud.getQualityButton();
        if (btn == null) return;
        final var ctx = requireContext().getApplicationContext();
        final String defaultPref = ctx.getString(R.string.picture_compression);
        final String pref = androidx.preference.PreferenceManager
                .getDefaultSharedPreferences(ctx)
                .getString("picture_compression", defaultPref);
        switch (pref == null ? defaultPref : pref) {
            case "hd": qualityMode = "hd"; break;
            case "original": qualityMode = "original"; break;
            default: qualityMode = "standard"; break;
        }
        hdEligible = readImageMaxEdge(imageUri) > eu.siacs.conversations.Config.IMAGE_HD_SIZE;
        // HD without a high-res source has no benefit — collapse the user's HD
        // pref to Standard for this image and let the button reflect that.
        if ("hd".equals(qualityMode) && !hdEligible) {
            qualityMode = "standard";
        }
        // Original stays in the cycle as the initial state when it's the user's
        // default. The first edit (or first tap) drops out of Original into
        // HD if the source supports it, otherwise Standard.
        originalInCycle = "original".equals(qualityMode);
        updateQualityLabel();
        btn.setOnClickListener(v -> {
            if (originalInCycle) {
                qualityMode = hdEligible ? "hd" : "standard";
                originalInCycle = false;
                if (!hdEligible) {
                    Toast.makeText(
                                    requireContext(),
                                    R.string.hd_not_available,
                                    Toast.LENGTH_SHORT)
                            .show();
                }
            } else if (!hdEligible) {
                // Locked at Standard for low-resolution sources.
                Toast.makeText(
                                requireContext(),
                                R.string.hd_not_available,
                                Toast.LENGTH_SHORT)
                        .show();
                return;
            } else if ("hd".equals(qualityMode)) {
                qualityMode = "standard";
            } else {
                qualityMode = "hd";
            }
            updateQualityLabel();
        });
    }

    private int readImageMaxEdge(@Nullable Uri uri) {
        if (uri == null) return 0;
        try (final var is = requireContext().getContentResolver().openInputStream(uri)) {
            final android.graphics.BitmapFactory.Options options =
                    new android.graphics.BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeStream(is, null, options);
            return Math.max(options.outWidth, options.outHeight);
        } catch (final Exception e) {
            return 0;
        }
    }

    private void updateQualityLabel() {
        final var btn = imageEditorHud.getQualityButton();
        if (btn == null) return;
        final String label;
        // Use text color (not alpha) for the dim state. The parent container
        // has animateLayoutChanges=true, and LayoutTransition's APPEARING
        // animator force-ramps alpha 0→1 every time the button comes back
        // from GONE — that wiped the dim state when returning from a mode
        // like DRAW. Text color isn't touched by the transition.
        final int color;
        switch (qualityMode) {
            case "standard":
                label = "HD";
                // Locked at Standard for low-res sources → very dim.
                // Eligible but currently Standard → still clearly dim but
                // a bit more readable so the user knows tapping does something.
                color = hdEligible ? 0x80FFFFFF : 0x4DFFFFFF;
                break;
            case "original":
                label = "Original";
                color = 0xFFFFFFFF;
                break;
            default:
                label = "HD";
                color = 0xFFFFFFFF;
                break;
        }
        btn.setText(label);
        btn.setAlpha(1f);
        btn.setTextColor(color);
    }

    private void changeEntityColor(int selectedColor) {
        if (currentSelection != null) {
            Renderer renderer = currentSelection.getRenderer();
            if (renderer instanceof ColorableRenderer) {
                ((ColorableRenderer) renderer).setColor(selectedColor);
                if (currentMode != ImageEditorHud.Mode.TEXT) {
                    refreshUniqueColors();
                }
            }
        }
    }

    private void startTextEntityEditing(@NonNull EditorElement textElement, boolean selectAll) {
        imageEditorView.startTextEditing(textElement, false, selectAll);
    }

    protected void addText() {
        int color = imageEditorHud.getActiveColor();
        MultiLineTextRenderer renderer = new MultiLineTextRenderer("", color);
        EditorElement element = new EditorElement(renderer, EditorModel.Z_TEXT);
        imageEditorView.getModel().addElementCentered(element, 1);
        imageEditorView.invalidate();
        currentSelection = element;
        startTextEntityEditing(element, true);
    }

    /**
     * Pushes the HUD's current mode into the editor view's gesture-flag set.
     * Called from both {@link #onModeStarted} (HUD-button initiated) and from
     * the selection listener after {@code enterMode(...)} (tap-on-element
     * initiated, which is intentionally silent so the mode-change side effects
     * like {@link #addText()} don't fire). Both paths still need the gesture
     * flags to match the new mode.
     */
    private void applyHudModeFlags(@NonNull ImageEditorHud.Mode mode) {
        currentMode = mode;
        // Only TEXT editing needs the keyboard; every other mode stays focus-
        // blocked so hardware-key shortcuts keep reaching dispatchKeyEvent.
        setFocusBlocked(mode != ImageEditorHud.Mode.TEXT);
        imageEditorView.setMode(ImageEditorView.Mode.MoveAndResize);
        imageEditorView.doneTextEditing();
        imageEditorView.setInCropMode(mode == ImageEditorHud.Mode.CROP);
        // Any non-NONE HUD mode counts as a tool being active — blocks
        // pinch-zoom and pan so they can't interfere with the tool's drag.
        imageEditorView.setToolActive(mode != ImageEditorHud.Mode.NONE);
        final boolean elementMode = mode == ImageEditorHud.Mode.TEXT
                || mode == ImageEditorHud.Mode.MOVE_DELETE;
        // Pinch-to-resize and one-finger drag on the selected element are
        // only allowed in TEXT / MOVE_DELETE — outside those, the canvas
        // owns every gesture.
        imageEditorView.setPinchResizeAllowed(elementMode);
        imageEditorView.setElementDragAllowed(elementMode);
    }

    @Override
    public void onModeStarted(@NonNull ImageEditorHud.Mode mode) {
        applyHudModeFlags(mode);

        final float thicknessMult = imageEditorHud.getThicknessMultiplier();
        switch (mode) {
            case CROP:
                imageEditorView.getModel().startCrop();
                // Always re-enter CROP at the FREE preset; the user picks
                // 1:1 / 4:3 / 16:9 from the preset row if they want one.
                imageEditorView.getModel().clearCropAspectPreset();
                imageEditorHud.resetCropAspect();
                break;
            case DRAW:
                imageEditorView.setDrawingBrushColor(android.graphics.Color.RED);
                imageEditorView.startDrawing(0.01f * thicknessMult, Paint.Cap.ROUND, false);
                break;
            case HIGHLIGHT:
                imageEditorView.setDrawingBrushColor((android.graphics.Color.YELLOW & 0x00FFFFFF) | 0x80000000);
                imageEditorView.startDrawing(0.03f * thicknessMult, Paint.Cap.SQUARE, false);
                break;
            case ERASE:
                imageEditorView.startDrawing(0.05f * thicknessMult, Paint.Cap.ROUND, false, true);
                break;
            case BLUR:
                // Matched to the eraser baseline (was 0.12 — far fatter than the
                // pen); still wide enough to cover meaningful pixels per stroke.
                imageEditorView.startDrawing(0.05f * thicknessMult, Paint.Cap.ROUND, true);
                break;
            case TEXT:
                addText();
                break;
            case MOVE_DELETE:
                break;
            case NONE:
                imageEditorView.getModel().doneCrop();
                currentSelection = null;
                refreshUniqueColors();
                break;
        }
    }

    @Override
    public void onColorChange(int color) {
        imageEditorView.setDrawingBrushColor(color);
        if (currentMode == ImageEditorHud.Mode.TEXT || currentMode == ImageEditorHud.Mode.MOVE_DELETE) {
            changeEntityColor(color);
        }
    }

    @Override
    public void onCropAspectChanged(@NonNull ImageEditorHud.CropAspect aspect) {
        if (aspect == ImageEditorHud.CropAspect.FREE) {
            imageEditorView.getModel().clearCropAspectPreset();
        } else {
            imageEditorView.getModel().setCropAspectPreset(aspect.aspectX, aspect.aspectY);
        }
    }

    @Override
    public void onThicknessChanged(float multiplier) {
        // Re-apply thickness for whichever brush tool is currently active so
        // the user sees the change immediately on the next stroke.
        switch (currentMode) {
            case DRAW:
                imageEditorView.setDrawingThickness(0.01f * multiplier);
                break;
            case HIGHLIGHT:
                imageEditorView.setDrawingThickness(0.03f * multiplier);
                break;
            case ERASE:
                imageEditorView.setDrawingThickness(0.05f * multiplier);
                break;
            case BLUR:
                imageEditorView.setDrawingThickness(0.05f * multiplier);
                break;
            default:
                // Ignore in non-brush modes.
                break;
        }
    }

    @Override
    public void onClose() {
        final var activity = getActivity();
        if (activity == null) return;
        // Forward EXTRA_FROM_CAMERA_SESSION from the launch intent so the
        // calling fragment knows this was a user-initiated cancel of a
        // camera-launched editor (and can re-open the camera for retake).
        // OS-pop / stack-clear paths skip setResult and return a null
        // Intent — by design we don't bring the flag through there.
        final Intent result = new Intent();
        final Intent launching = activity.getIntent();
        final boolean fromCamera = launching != null
                && launching.getBooleanExtra(
                        eu.siacs.conversations.ui.ConversationFragment
                                .EXTRA_FROM_CAMERA_SESSION,
                        false);
        if (fromCamera) {
            result.putExtra(
                    eu.siacs.conversations.ui.ConversationFragment.EXTRA_FROM_CAMERA_SESSION,
                    true);
        }
        activity.setResult(Activity.RESULT_CANCELED, result);
        activity.finish();
    }

    @Override
    public void onUndo() {
        imageEditorView.getModel().undo();
        refreshUniqueColors();
    }

    @Override
    public void onDelete() {
        imageEditorView.deleteElement(currentSelection);
        refreshUniqueColors();
    }

    @Override
    public void onFlipHorizontal() {
        imageEditorView.getModel().flipHorizontal();
    }

    @Override
    public void onRotate90AntiClockwise() {
        imageEditorView.getModel().rotate90anticlockwise();
    }

    @Override
    public void onRequestFullScreen(boolean fullScreen, boolean hideKeyboard) {}

    @Override
    public void onSave() {
        finishWithResult(false);
    }

    @Override
    public void onSend() {
        finishWithResult(true);
    }

    private void finishWithResult(final boolean sendDirectly) {
        final Activity activity = getActivity();
        if (activity == null) return;

        // No changes — return the original image as-is, no re-encoding
        if (!imageEditorView.getModel().isChanged()) {
            Intent intent = new Intent();
            intent.setData(imageUri);
            if (activity.getIntent().hasExtra("edit_index")) {
                intent.putExtra("edit_index",
                        activity.getIntent().getIntExtra("edit_index", -1));
            }
            if (sendDirectly) intent.putExtra("send_directly", true);
            intent.putExtra(EXTRA_QUALITY_MODE, qualityMode);
            intent.putExtra(EXTRA_VIEW_ONCE, viewOnce);
            activity.setResult(RESULT_OK, intent);
            activity.finish();
            return;
        }

        new Thread(() -> {
            final Bitmap bitmap = imageEditorView.getModel().render(activity);
            if (bitmap == null) return;

            try {
                final File output = new File(activity.getCacheDir(), "edited_image_" + System.currentTimeMillis() + ".jpg");
                try (FileOutputStream fos = new FileOutputStream(output)) {
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 85, fos);
                }
                bitmap.recycle();

                final Uri uri = Uri.fromFile(output);
                activity.runOnUiThread(() -> {
                    Intent intent = new Intent();
                    intent.setData(uri);
                    if (activity.getIntent().hasExtra("edit_index")) {
                        intent.putExtra("edit_index",
                                activity.getIntent().getIntExtra("edit_index", -1));
                    }
                    if (sendDirectly) intent.putExtra("send_directly", true);
                    intent.putExtra(EXTRA_QUALITY_MODE, qualityMode);
                    intent.putExtra(EXTRA_VIEW_ONCE, viewOnce);
                    activity.setResult(RESULT_OK, intent);
                    activity.finish();
                });
            } catch (final IOException e) {
                e.printStackTrace();
            }
        }).start();
    }

    /**
     * Hardware-keyboard shortcuts for the photo editor (dispatched from
     * {@link ScribbleActivity}). Arrow keys are swallowed so D-pad navigation
     * never moves focus / paints a focus highlight on the tool buttons. While a
     * text annotation is being typed, nothing is intercepted so the keystrokes
     * reach the EditText.
     *
     */
    public boolean handleKeyShortcut(@NonNull final android.view.KeyEvent event) {
        if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
        if (imageEditorHud == null || imageEditorView == null) return false;
        // Typing into a text annotation — let every key through.
        if (imageEditorView.isTextEditing()) return false;
        switch (event.getKeyCode()) {
            case android.view.KeyEvent.KEYCODE_DPAD_UP:
            case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
            case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
            case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
                return true; // no focus highlight in the editor
            case android.view.KeyEvent.KEYCODE_SPACE:
            case android.view.KeyEvent.KEYCODE_ENTER:
            case android.view.KeyEvent.KEYCODE_NUMPAD_ENTER:
            case android.view.KeyEvent.KEYCODE_DPAD_CENTER:
            case android.view.KeyEvent.KEYCODE_S: // 's' sends, like Space
                return imageEditorHud.clickSend() || imageEditorHud.clickConfirm();
            case android.view.KeyEvent.KEYCODE_A:
                return imageEditorHud.clickSave() || imageEditorHud.clickConfirm();
            case android.view.KeyEvent.KEYCODE_H:
                return imageEditorHud.clickQuality();
            case android.view.KeyEvent.KEYCODE_O:
                return imageEditorHud.clickViewOnce();
            case android.view.KeyEvent.KEYCODE_X:
                // 'x' only exits the active tool; it must never close the editor.
                imageEditorHud.exitActiveTool();
                return true;
            default:
                return false;
        }
    }

    private void refreshUniqueColors() {
        java.util.Set<Integer> colors = imageEditorView.getModel().getUniqueColorsIgnoringAlpha();
        colors.remove(0xFFFFFFFF); // skip default white
        imageEditorHud.setColorPalette(colors);
    }

    private void onUndoRedoAvailabilityChanged(boolean undoAvailable, boolean redoAvailable) {
        imageEditorHud.setUndoAvailability(undoAvailable);
        // First edit drops out of Original — the edit needs to be re-encoded
        // anyway, so pick HD if the source can support it, otherwise Standard.
        if (undoAvailable && originalInCycle) {
            qualityMode = hdEligible ? "hd" : "standard";
            originalInCycle = false;
            updateQualityLabel();
        }
    }

    private final ImageEditorView.TapListener selectionListener =
            new ImageEditorView.TapListener() {
                @Override
                public void onEntityDown(@Nullable EditorElement editorElement) {
                    if (editorElement == null) {
                        // Stay in TEXT / MOVE_DELETE on a stray empty-canvas
                        // touch — the only way out of those modes is the
                        // top-left check button (HUD's closeButton, which
                        // shows ic_check_24dp while a mode is active).
                        final ImageEditorHud.Mode mode =
                                imageEditorHud.getCurrentMode();
                        if (mode == ImageEditorHud.Mode.TEXT
                                || mode == ImageEditorHud.Mode.MOVE_DELETE) {
                            return;
                        }
                        currentSelection = null;
                        imageEditorHud.enterMode(ImageEditorHud.Mode.NONE);
                        applyHudModeFlags(ImageEditorHud.Mode.NONE);
                        imageEditorView.doneTextEditing();
                    }
                }

                @Override
                public void onEntitySingleTap(@Nullable EditorElement editorElement) {
                    currentSelection = editorElement;
                    if (currentSelection != null) {
                        if (editorElement.getRenderer() instanceof MultiLineTextRenderer) {
                            setTextElement(editorElement,
                                    (ColorableRenderer) editorElement.getRenderer(),
                                    imageEditorView.isTextEditing());
                        } else {
                            imageEditorHud.enterMode(ImageEditorHud.Mode.MOVE_DELETE);
                            applyHudModeFlags(ImageEditorHud.Mode.MOVE_DELETE);
                        }
                    }
                }

                @Override
                public void onEntityDoubleTap(@NonNull EditorElement editorElement) {
                    currentSelection = editorElement;
                    if (editorElement.getRenderer() instanceof MultiLineTextRenderer) {
                        setTextElement(editorElement,
                                (ColorableRenderer) editorElement.getRenderer(), true);
                    }
                }

                private void setTextElement(@NonNull EditorElement editorElement,
                        @NonNull ColorableRenderer colorableRenderer, boolean startEditing) {
                    int color = colorableRenderer.getColor();
                    imageEditorHud.enterMode(ImageEditorHud.Mode.TEXT);
                    applyHudModeFlags(ImageEditorHud.Mode.TEXT);
                    imageEditorHud.setActiveColor(color);
                    if (startEditing) {
                        startTextEntityEditing(editorElement, false);
                    }
                }
            };
}
