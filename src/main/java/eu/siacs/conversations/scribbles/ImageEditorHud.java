package eu.siacs.conversations.scribbles;

import android.content.Context;
import android.graphics.Color;
import android.util.AttributeSet;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import eu.siacs.conversations.R;
import eu.siacs.conversations.scribbles.widget.ColorPaletteAdapter;
import eu.siacs.conversations.scribbles.widget.VerticalSlideColorPicker;

/**
 * The HUD (heads-up display) that contains all of the tools for interacting with {@link
 * eu.siacs.conversations.imageeditor.ImageEditorView}
 */
public final class ImageEditorHud extends LinearLayout {

  private View cropButton;
  private View cropFlipButton;
  private View cropRotateButton;
  private View drawButton;
  private View highlightButton;
  private View eraserButton;
  private View blurButton;
  private View textButton;
  private View stickerButton;
  private View closeButton;
  private View undoButton;
  private View saveButton;
  private View sendButton;
  private View deleteButton;
  private View thicknessSelector;
  private View thicknessSmall;
  private View thicknessMedium;
  private View thicknessLarge;
  private View thicknessXLarge;
  private View cropAspectSelector;
  private View cropAspectFree;
  private View cropAspect1x1;
  private View cropAspect4x3;
  private View cropAspect16x9;

  /** Selected crop preset. FREE = no aspect lock; the other three constrain
   * the aspect to the named ratio. Default is FREE. */
  public enum CropAspect {
    FREE(0f, 0f),
    SQUARE(1f, 1f),
    RATIO_4_3(4f, 3f),
    RATIO_16_9(16f, 9f),
    RATIO_3_4(3f, 4f),
    RATIO_9_16(9f, 16f);

    public final float aspectX;
    public final float aspectY;

    CropAspect(float aspectX, float aspectY) {
      this.aspectX = aspectX;
      this.aspectY = aspectY;
    }
  }

  private CropAspect cropAspect = CropAspect.FREE;

  /** Thickness multipliers applied to each tool's per-mode default. */
  public static final float THICKNESS_MULT_SMALL = 0.5f;
  public static final float THICKNESS_MULT_MEDIUM = 1.0f;
  public static final float THICKNESS_MULT_LARGE = 1.75f;
  public static final float THICKNESS_MULT_XLARGE = 2.75f;

  private static final int THICKNESS_LEVEL_SMALL = 1;
  private static final int THICKNESS_LEVEL_MEDIUM = 2;
  private static final int THICKNESS_LEVEL_LARGE = 3;
  private static final int THICKNESS_LEVEL_XLARGE = 4;

  /** 1 = small, 2 = medium (default), 3 = large, 4 = extra-large. */
  private int thicknessLevel = THICKNESS_LEVEL_MEDIUM;
  private View confirmButton;
  private TextView qualityButton;
  private android.widget.ImageView viewOnceButton;
  private boolean storyMode;
  private boolean editOnly;
  private VerticalSlideColorPicker colorPicker;
  private RecyclerView colorPalette;
  private View scribbleBlurHelpText;

  @NonNull private EventListener eventListener = NULL_EVENT_LISTENER;
  @Nullable private ColorPaletteAdapter colorPaletteAdapter;

  private final Map<Mode, Set<View>> visibilityModeMap = new HashMap<>();
  private final Set<View> allViews = new HashSet<>();

  private Mode currentMode;
  private boolean undoAvailable;

  public ImageEditorHud(@NonNull Context context) {
    super(context);
    initialize();
  }

  public ImageEditorHud(@NonNull Context context, @Nullable AttributeSet attrs) {
    super(context, attrs);
    initialize();
  }

  public ImageEditorHud(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
    super(context, attrs, defStyleAttr);
    initialize();
  }

  private void initialize() {
    inflate(getContext(), R.layout.image_editor_hud, this);
    setOrientation(VERTICAL);

    cropButton = findViewById(R.id.scribble_crop_button);
    cropFlipButton = findViewById(R.id.scribble_crop_flip);
    cropRotateButton = findViewById(R.id.scribble_crop_rotate);
    colorPalette = findViewById(R.id.scribble_color_palette);
    drawButton = findViewById(R.id.scribble_draw_button);
    highlightButton = findViewById(R.id.scribble_highlight_button);
    eraserButton = findViewById(R.id.scribble_eraser_button);
    blurButton = findViewById(R.id.scribble_blur_button);
    textButton = findViewById(R.id.scribble_text_button);
    stickerButton = findViewById(R.id.scribble_sticker_button);
    closeButton = findViewById(R.id.scribble_close_button);
    undoButton = findViewById(R.id.scribble_undo_button);
    saveButton = findViewById(R.id.scribble_save_button);
    sendButton = findViewById(R.id.scribble_send_button);
    deleteButton = findViewById(R.id.scribble_delete_button);
    confirmButton = findViewById(R.id.scribble_confirm_button);
    confirmButton.setVisibility(GONE);
    qualityButton = findViewById(R.id.scribble_quality_button);
    viewOnceButton = findViewById(R.id.scribble_view_once_button);
    colorPicker = findViewById(R.id.scribble_color_picker);
    scribbleBlurHelpText = findViewById(R.id.scribble_blur_help_text);
    thicknessSelector = findViewById(R.id.scribble_thickness_selector);
    thicknessSmall = findViewById(R.id.scribble_thickness_small);
    thicknessMedium = findViewById(R.id.scribble_thickness_medium);
    thicknessLarge = findViewById(R.id.scribble_thickness_large);
    thicknessXLarge = findViewById(R.id.scribble_thickness_xlarge);
    cropAspectSelector = findViewById(R.id.scribble_crop_aspect_selector);
    cropAspectFree = findViewById(R.id.scribble_crop_aspect_free);
    cropAspect1x1 = findViewById(R.id.scribble_crop_aspect_1_1);
    cropAspect4x3 = findViewById(R.id.scribble_crop_aspect_4_3);
    cropAspect16x9 = findViewById(R.id.scribble_crop_aspect_16_9);

    initializeViews();
    initializeVisibilityMap();
    setMode(Mode.NONE);
    setupOrientationListener();
    applySystemBarInsets();
  }

  private void applySystemBarInsets() {
    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this, (v, windowInsets) -> {
      var insets = windowInsets.getInsets(
              androidx.core.view.WindowInsetsCompat.Type.systemBars());
      setPadding(insets.left, insets.top, insets.right, insets.bottom);
      return windowInsets;
    });
  }

  private void setupOrientationListener() {
    // Activity handles rotation via fullSensor — no manual button rotation needed
  }

  private void initializeVisibilityMap() {
    setVisibleViewsWhenInMode(
        Mode.NONE,
        drawButton,
        highlightButton,
        blurButton,
        textButton,
        stickerButton,
        cropButton,
        undoButton,
        saveButton,
        sendButton,
        viewOnceButton,
        qualityButton);

    setVisibleViewsWhenInMode(Mode.DRAW, undoButton, colorPicker, thicknessSelector);

    setVisibleViewsWhenInMode(Mode.HIGHLIGHT, undoButton, colorPicker, thicknessSelector);

    setVisibleViewsWhenInMode(Mode.ERASE, undoButton, thicknessSelector);

    setVisibleViewsWhenInMode(Mode.BLUR, undoButton, scribbleBlurHelpText, thicknessSelector);

    setVisibleViewsWhenInMode(Mode.TEXT, deleteButton, colorPicker);

    setVisibleViewsWhenInMode(Mode.MOVE_DELETE, deleteButton, colorPicker);

    setVisibleViewsWhenInMode(
        Mode.CROP, cropFlipButton, cropRotateButton, undoButton, cropAspectSelector);

    for (Set<View> views : visibilityModeMap.values()) {
      allViews.addAll(views);
    }
  }

  private void setVisibleViewsWhenInMode(Mode mode, View... views) {
    visibilityModeMap.put(mode, new HashSet<>(Arrays.asList(views)));
  }

  private void initializeViews() {
    closeButton.setOnClickListener(v -> {
      if (currentMode != Mode.NONE) {
        setMode(Mode.NONE);
      } else {
        eventListener.onClose();
      }
    });
    undoButton.setOnClickListener(v -> eventListener.onUndo());

    deleteButton.setOnClickListener(
        v -> {
          eventListener.onDelete();
          setMode(Mode.NONE);
        });

    cropButton.setOnClickListener(v -> setMode(Mode.CROP));
    cropFlipButton.setOnClickListener(v -> eventListener.onFlipHorizontal());
    cropRotateButton.setOnClickListener(v -> eventListener.onRotate90AntiClockwise());

    colorPaletteAdapter = new ColorPaletteAdapter();
    colorPaletteAdapter.setEventListener(colorPicker::setActiveColor);

    colorPalette.setLayoutManager(new LinearLayoutManager(getContext()));
    colorPalette.setAdapter(colorPaletteAdapter);

    drawButton.setOnClickListener(v -> setMode(Mode.DRAW));
    eraserButton.setOnClickListener(v -> setMode(Mode.ERASE));
    blurButton.setOnClickListener(v -> setMode(Mode.BLUR));
    highlightButton.setOnClickListener(v -> setMode(Mode.HIGHLIGHT));
    textButton.setOnClickListener(v -> setMode(Mode.TEXT));
    saveButton.setOnClickListener(v -> eventListener.onSave());
    sendButton.setOnClickListener(v -> eventListener.onSend());
    stickerButton.setVisibility(GONE); // Stickers/emoji not supported

    thicknessSmall.setOnClickListener(v -> setThicknessLevel(THICKNESS_LEVEL_SMALL));
    thicknessMedium.setOnClickListener(v -> setThicknessLevel(THICKNESS_LEVEL_MEDIUM));
    thicknessLarge.setOnClickListener(v -> setThicknessLevel(THICKNESS_LEVEL_LARGE));
    thicknessXLarge.setOnClickListener(v -> setThicknessLevel(THICKNESS_LEVEL_XLARGE));
    updateThicknessHighlight();

    cropAspectFree.setOnClickListener(v -> setCropAspect(CropAspect.FREE));
    cropAspect1x1.setOnClickListener(v -> setCropAspect(CropAspect.SQUARE));
    cropAspect4x3.setOnClickListener(v -> setCropAspect(CropAspect.RATIO_4_3));
    cropAspect16x9.setOnClickListener(v -> setCropAspect(CropAspect.RATIO_16_9));
    updateCropAspectHighlight();
  }

  /** Reset to FREE whenever crop mode is freshly entered so the user starts
   * from a known state. */
  public void resetCropAspect() {
    cropAspect = CropAspect.FREE;
    updateCropAspectHighlight();
  }

  private void setCropAspect(@NonNull CropAspect aspect) {
    if (cropAspect == aspect) {
      return;
    }
    cropAspect = aspect;
    updateCropAspectHighlight();
    eventListener.onCropAspectChanged(aspect);
  }

  private void updateCropAspectHighlight() {
    cropAspectFree.setSelected(cropAspect == CropAspect.FREE);
    cropAspect1x1.setSelected(cropAspect == CropAspect.SQUARE);
    if (backgroundMode) {
      cropAspect4x3.setSelected(cropAspect == CropAspect.RATIO_3_4);
      cropAspect16x9.setSelected(cropAspect == CropAspect.RATIO_9_16);
    } else {
      cropAspect4x3.setSelected(cropAspect == CropAspect.RATIO_4_3);
      cropAspect16x9.setSelected(cropAspect == CropAspect.RATIO_16_9);
    }
  }

  public float getThicknessMultiplier() {
    return switch (thicknessLevel) {
      case THICKNESS_LEVEL_SMALL -> THICKNESS_MULT_SMALL;
      case THICKNESS_LEVEL_LARGE -> THICKNESS_MULT_LARGE;
      case THICKNESS_LEVEL_XLARGE -> THICKNESS_MULT_XLARGE;
      default -> THICKNESS_MULT_MEDIUM;
    };
  }

  private void setThicknessLevel(final int level) {
    if (thicknessLevel == level) {
      return;
    }
    thicknessLevel = level;
    updateThicknessHighlight();
    eventListener.onThicknessChanged(getThicknessMultiplier());
  }

  private void updateThicknessHighlight() {
    // Drives the background selector drawable — selected button shows a
    // white ring; unselected stays as the regular translucent disc.
    thicknessSmall.setSelected(thicknessLevel == THICKNESS_LEVEL_SMALL);
    thicknessMedium.setSelected(thicknessLevel == THICKNESS_LEVEL_MEDIUM);
    thicknessLarge.setSelected(thicknessLevel == THICKNESS_LEVEL_LARGE);
    thicknessXLarge.setSelected(thicknessLevel == THICKNESS_LEVEL_XLARGE);
  }

  public void hideSendButton() {
    editOnly = true;
    sendButton.setVisibility(GONE);
    final Set<View> noneViews = visibilityModeMap.get(Mode.NONE);
    if (noneViews != null) noneViews.remove(sendButton);
  }

  /** Reconfigure the top-right action area for the custom-background
   *  picker flow: hide HD/attach/send (those would create attachments or
   *  send a message), and re-purpose the checkmark confirm button as the
   *  single finalizer that returns the edited image to the caller. The
   *  confirm button is wired into the visibility map for {@link Mode#NONE}
   *  only — entering any tool (CROP/DRAW/etc.) hides it the same way the
   *  send/attach buttons hide, so it can't sit over the per-tool UI.
   *
   *  Also swaps the crop aspect presets from the chat-attachment defaults
   *  (4:3 / 16:9 — landscape) to portrait-oriented 3:4 / 9:16 since chat
   *  backgrounds are shown on a portrait phone screen. */
  public void setBackgroundMode(boolean backgroundMode) {
    if (!backgroundMode) return;
    this.backgroundMode = true;
    editOnly = true;
    qualityButton.setVisibility(GONE);
    if (viewOnceButton != null) viewOnceButton.setVisibility(GONE);
    saveButton.setVisibility(GONE);
    sendButton.setVisibility(GONE);
    confirmButton.setVisibility(VISIBLE);
    // Remove from the per-mode visibility maps so setMode() can't bring
    // them back on tool switches.
    for (final Set<View> views : visibilityModeMap.values()) {
      views.remove(qualityButton);
      if (viewOnceButton != null) views.remove(viewOnceButton);
      views.remove(saveButton);
      views.remove(sendButton);
    }
    // Make confirmButton mode-aware: visible only in NONE.
    final Set<View> noneViews = visibilityModeMap.get(Mode.NONE);
    if (noneViews != null) noneViews.add(confirmButton);
    allViews.add(confirmButton);
    confirmButton.setOnClickListener(v -> eventListener.onSave());
    // Re-label and re-wire the last two crop preset pills as 3:4 / 9:16.
    if (cropAspect4x3 instanceof TextView t43) {
      t43.setText(R.string.crop_aspect_3_4);
    }
    if (cropAspect16x9 instanceof TextView t916) {
      t916.setText(R.string.crop_aspect_9_16);
    }
    cropAspect4x3.setOnClickListener(v -> setCropAspect(CropAspect.RATIO_3_4));
    cropAspect16x9.setOnClickListener(v -> setCropAspect(CropAspect.RATIO_9_16));
  }

  /** Whether {@link #setBackgroundMode} was applied. The crop-preset row
   *  uses this to decide which enum values its 3rd / 4th buttons should
   *  match against in {@link #updateCropAspectHighlight}. */
  private boolean backgroundMode = false;

  public void setStoryMode(boolean storyMode) {
    this.storyMode = storyMode;
    if (storyMode) {
      saveButton.setVisibility(GONE);
    }
  }

  public void setColorPalette(@NonNull Set<Integer> colors) {
    if (colorPaletteAdapter != null) {
      colorPaletteAdapter.setColors(colors);
    }
  }

  public int getActiveColor() {
    return colorPicker.getActiveColor();
  }

  public TextView getQualityButton() {
    return qualityButton;
  }

  public android.widget.ImageView getViewOnceButton() {
    return viewOnceButton;
  }

  public void setActiveColor(int color) {
    colorPicker.setActiveColor(color, false);
  }

  // --- Keyboard-shortcut helpers ---------------------------------------
  // Each fires a control only when it's actually shown, so a shortcut can't
  // trigger a button that the current mode / launch flags hid.
  public boolean clickSend() {
    return clickIfUsable(sendButton);
  }

  public boolean clickSave() {
    return clickIfUsable(saveButton);
  }

  public boolean clickConfirm() {
    return clickIfUsable(confirmButton);
  }

  public boolean clickQuality() {
    return clickIfUsable(qualityButton);
  }

  public boolean clickViewOnce() {
    return clickIfUsable(viewOnceButton);
  }

  /** Close / check button — always present; exits the active tool or closes. */
  public void clickClose() {
    closeButton.performClick();
  }

  /**
   * Exits the active tool if one is active; returns true when a tool was exited.
   * Unlike {@link #clickClose()} this never closes the editor — it's the 'x'
   * key shortcut, which must only back out of a tool.
   */
  public boolean exitActiveTool() {
    if (currentMode != Mode.NONE) {
      setMode(Mode.NONE);
      return true;
    }
    return false;
  }

  private boolean clickIfUsable(@Nullable final View v) {
    if (v != null && v.getVisibility() == VISIBLE && v.isEnabled()) {
      v.performClick();
      return true;
    }
    return false;
  }

  public void setEventListener(@Nullable EventListener eventListener) {
    this.eventListener = eventListener != null ? eventListener : NULL_EVENT_LISTENER;
  }

  public void enterMode(@NonNull Mode mode) {
    setMode(mode, false);
  }

  @NonNull
  public Mode getCurrentMode() {
    return currentMode;
  }

  public void setMode(@NonNull Mode mode) {
    setMode(mode, true);
  }

  private void setMode(@NonNull Mode mode, boolean notify) {
    this.currentMode = mode;
    updateButtonVisibility(mode);
    ((ImageView) closeButton).setImageResource(mode == Mode.NONE
            ? R.drawable.ic_close_24dp : R.drawable.ic_check_24dp);


    switch (mode) {
      case DRAW:
        presentModeDraw();
        break;
      case HIGHLIGHT:
        presentModeHighlight();
        break;
      case TEXT:
      case MOVE_DELETE:
        presentModeText();
        break;
      case BLUR:
        presentModeBlur();
        break;
    }

    if (notify) {
      eventListener.onModeStarted(mode);
    }
    eventListener.onRequestFullScreen(mode != Mode.NONE, mode != Mode.TEXT);
  }

  private void updateButtonVisibility(@NonNull Mode mode) {
    Set<View> visibleButtons = visibilityModeMap.get(mode);
    for (View button : allViews) {
      int hidden = (button == undoButton) ? INVISIBLE : GONE;
      button.setVisibility(buttonIsVisible(visibleButtons, button) ? VISIBLE : hidden);
    }
  }

  private boolean buttonIsVisible(@Nullable Set<View> visibleButtons, @NonNull View button) {
    if (visibleButtons == null || !visibleButtons.contains(button)) return false;
    if (button == undoButton && !undoAvailable) return false;
    if (button == saveButton && storyMode) return false;
    return true;
  }

  private void presentModeBlur() {
    colorPicker.setOnColorChangeListener(standardOnColorChangeListener);
    colorPicker.setActiveColor(Color.WHITE, false);
  }

  private void presentModeDraw() {
    colorPicker.setOnColorChangeListener(standardOnColorChangeListener);
    colorPicker.setActiveColor(Color.RED, false);
  }

  private void presentModeHighlight() {
    colorPicker.setOnColorChangeListener(highlightOnColorChangeListener);
    colorPicker.setActiveColor(Color.YELLOW, false);
  }

  private void presentModeText() {
    colorPicker.setOnColorChangeListener(standardOnColorChangeListener);
    colorPicker.setActiveColor(Color.WHITE, false);
  }

  private final VerticalSlideColorPicker.OnColorChangeListener standardOnColorChangeListener =
      selectedColor -> eventListener.onColorChange(selectedColor);

  private final VerticalSlideColorPicker.OnColorChangeListener highlightOnColorChangeListener =
      selectedColor -> eventListener.onColorChange(replaceAlphaWith128(selectedColor));

  private static int replaceAlphaWith128(int color) {
    return color & ~0xff000000 | 0x80000000;
  }

  public void setUndoAvailability(boolean undoAvailable) {
    this.undoAvailable = undoAvailable;

    undoButton.setVisibility(
        buttonIsVisible(visibilityModeMap.get(currentMode), undoButton) ? VISIBLE : INVISIBLE);
  }

  public enum Mode {
    NONE,
    CROP,
    TEXT,
    DRAW,
    HIGHLIGHT,
    ERASE,
    BLUR,
    MOVE_DELETE,
  }

  public interface EventListener {
    void onModeStarted(@NonNull Mode mode);

    void onColorChange(int color);

    void onClose();

    void onUndo();

    void onDelete();

    void onSave();

    void onSend();

    void onFlipHorizontal();

    void onRotate90AntiClockwise();

    void onRequestFullScreen(boolean fullScreen, boolean hideKeyboard);

    /** Fires when the user picks a different thickness level. */
    default void onThicknessChanged(float multiplier) {}

    /** Fires when the user picks a different crop aspect preset. */
    default void onCropAspectChanged(@NonNull CropAspect aspect) {}
  }

  private static final EventListener NULL_EVENT_LISTENER =
      new EventListener() {

        @Override
        public void onModeStarted(@NonNull Mode mode) {}

        @Override
        public void onColorChange(int color) {}

        @Override
        public void onClose() {}

        @Override
        public void onUndo() {}

        @Override
        public void onDelete() {}

        @Override
        public void onSave() {}

        @Override
        public void onSend() {}

        @Override
        public void onFlipHorizontal() {}

        @Override
        public void onRotate90AntiClockwise() {}

        @Override
        public void onRequestFullScreen(boolean fullScreen, boolean hideKeyboard) {}
      };

  @Override
  protected void onDetachedFromWindow() {
    super.onDetachedFromWindow();
  }
}
