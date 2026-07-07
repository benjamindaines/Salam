package eu.siacs.conversations.ui.widget;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.preference.PreferenceManager;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import eu.siacs.conversations.R;
import eu.siacs.conversations.utils.EmojiCatalog;

/** Curated emoji picker driven by the shared emoji_catalog.json. */
public class CuratedEmojiPickerView extends LinearLayout {

    // Emoji grid columns are derived from the screen width (roughly one cell per
    // TARGET_CELL_DP) instead of a fixed count, so wide screens show more columns
    // and narrow ones fewer. Clamped to a sensible range.
    private static final float TARGET_CELL_DP = 46f;
    private static final int MIN_GRID_COLUMNS = 6;
    private static final int MAX_GRID_COLUMNS = 14;
    private int gridColumns = 8;
    private static final int MAX_RECENTS = 32;
    static final String PREF_SKIN_TONE = "emoji_skin_tone";
    private static final String PREF_RECENTS = "emoji_recents";
    private static final String RECENTS_SEP = "\u001F";
    private static final String RECENT_CATEGORY_NAME = "Recent";

    // Fitzpatrick skin tone modifiers
    static final String[] SKIN_TONES = {
            "\uD83C\uDFFB", "\uD83C\uDFFC", "\uD83C\uDFFD", "\uD83C\uDFFE", "\uD83C\uDFFF"
    };
    static final Set<String> SKIN_TONE_BASE = new HashSet<>(Arrays.asList(
            "👋","🤚","🖐️","✋","🖖","🫱","🫲","🫳","🫴","🫷","🫸","👌","🤌","🤏","✌️","🫰","🤙",
            "👈","👉","👆","👇","☝️","🫵","👍","👎","✊","👊","🤛","🤜","👏","🫶",
            "👐","🤲","🤝","✍️","💪"
    ));

    private EmojiCatalog catalog;
    private RecyclerView grid;
    private LinearLayout tabsContainer;
    private EditText searchInput;
    private ImageButton backspaceBtn;
    private ImageButton spaceBtn;
    private int activeCategory = 0;
    private List<String> currentEmojis = new ArrayList<>();
    private final List<Object> flatItems = new ArrayList<>();
    private final List<Integer> categoryPositions = new ArrayList<>();
    private final EmojiAdapter adapter = new EmojiAdapter();
    private boolean isSearching = false;
    private Consumer<String> onEmojiPickedListener;
    private Runnable onBackspaceListener;
    private Runnable onSpaceListener;
    private View topExitTarget;
    private String skinTone;
    private final List<String> recents = new ArrayList<>();

    public CuratedEmojiPickerView(Context context) { this(context, null); }
    public CuratedEmojiPickerView(Context context, @Nullable AttributeSet attrs) { this(context, attrs, 0); }
    public CuratedEmojiPickerView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setOrientation(VERTICAL);
        LayoutInflater.from(context).inflate(R.layout.view_curated_emoji_picker, this, true);
        // Absorb taps on empty areas of the panel so they don't fall through to
        // the chat (or the dismiss scrim) behind it. Must stay non-focusable so
        // the whole panel never becomes a D-pad highlight target.
        setClickable(true);
        setFocusable(false);
        setFocusableInTouchMode(false);
        loadSkinTone();
        init();
    }

    private void init() {
        catalog = EmojiCatalog.get(getContext());
        tabsContainer = findViewById(R.id.emoji_tabs);
        // Keep D-pad/arrow focus out of the category tabs — navigation stays in
        // the search field and emoji grid. The tabs sit inside a
        // HorizontalScrollView, which is itself focusable and would take focus
        // (highlighting the whole bar), so block BOTH the scroll view and the
        // inner container, plus make them non-focusable. Taps still work.
        final View tabsScroll = findViewById(R.id.emoji_tabs_scroll);
        if (tabsScroll instanceof ViewGroup tabsScrollGroup) {
            tabsScrollGroup.setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
            tabsScrollGroup.setFocusable(false);
            tabsScrollGroup.setFocusableInTouchMode(false);
        }
        tabsContainer.setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        tabsContainer.setFocusable(false);
        tabsContainer.setFocusableInTouchMode(false);
        searchInput = findViewById(R.id.emoji_search);
        grid = findViewById(R.id.emoji_grid);
        gridColumns = computeGridColumns();
        final GridLayoutManager glm = new GridLayoutManager(getContext(), gridColumns);
        glm.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override public int getSpanSize(int position) {
                if (isSearching) return 1;
                return (position < flatItems.size() && flatItems.get(position) instanceof String
                        && ((String) flatItems.get(position)).startsWith("\u0000"))
                        ? gridColumns : 1;
            }
        });
        grid.setLayoutManager(glm);
        grid.setAdapter(adapter);
        // The grid container must not itself be a D-pad stop (only its emoji
        // cells are), otherwise focus can land on the RecyclerView as a whole.
        grid.setFocusable(false);
        grid.setFocusableInTouchMode(false);
        grid.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (isSearching) return;
                final int firstVisible = glm.findFirstVisibleItemPosition();
                int cat = 0;
                for (int i = categoryPositions.size() - 1; i >= 0; i--) {
                    if (firstVisible >= categoryPositions.get(i)) { cat = i; break; }
                }
                if (cat != activeCategory) {
                    activeCategory = cat;
                    updateTabHighlight();
                    scrollTabIntoView(cat);
                }
            }
        });
        loadRecents();
        renderTabs();
        buildFlatList();
        // Start on Recent if has recents, else Smileys
        final int startCategory = recents.isEmpty() ? 1 : 0;
        if (startCategory < categoryPositions.size()) {
            glm.scrollToPositionWithOffset(categoryPositions.get(startCategory), 0);
            activeCategory = startCategory;
            updateTabHighlight();
        }
        backspaceBtn = findViewById(R.id.emoji_backspace);
        // Keep the space/backspace buttons out of D-pad navigation so Up from the
        // grid reliably reaches the search field. Taps still work.
        backspaceBtn.setFocusable(false);
        final Runnable doBackspace = () -> {
            final android.text.Editable e = searchInput.getText();
            final int len = e.length();
            if (len > 0) {
                e.delete(previousEmojiBoundary(e, len), len);
            } else if (onBackspaceListener != null) {
                onBackspaceListener.run();
            }
        };
        final android.os.Handler repeatHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        final Runnable[] repeatRunnable = new Runnable[1];
        repeatRunnable[0] = () -> {
            doBackspace.run();
            repeatHandler.postDelayed(repeatRunnable[0], 50);
        };
        backspaceBtn.setOnClickListener(v -> doBackspace.run());
        backspaceBtn.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    repeatHandler.postDelayed(repeatRunnable[0], 400);
                    break;
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    repeatHandler.removeCallbacks(repeatRunnable[0]);
                    break;
            }
            return false;
        });
        spaceBtn = findViewById(R.id.emoji_space);
        spaceBtn.setFocusable(false);
        spaceBtn.setOnClickListener(v -> {
            if (searchInput.hasFocus()) {
                final android.text.Editable e = searchInput.getText();
                final int sel = Math.max(0, searchInput.getSelectionEnd());
                e.insert(sel, " ");
            } else if (onSpaceListener != null) {
                onSpaceListener.run();
            }
        });
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                onSearchChanged(s.toString());
            }
        });
        // Down out of the search field drops into the emoji grid.
        searchInput.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                    && keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                return focusFirstEmoji();
            }
            return false;
        });
    }

    /** Type-to-search: focus the search field and seed the typed character when
     *  it isn't already focused. Returns true when consumed. */
    public boolean typeToSearch(final android.view.KeyEvent event) {
        if (searchInput == null || searchInput.hasFocus()) {
            return false;
        }
        if (event.isCtrlPressed() || event.isAltPressed() || event.isMetaPressed()) {
            return false;
        }
        final int keyCode = event.getKeyCode();
        if (keyCode == android.view.KeyEvent.KEYCODE_SPACE || !event.isPrintingKey()) {
            return false;
        }
        final int unicodeChar = event.getUnicodeChar();
        if (unicodeChar == 0
                || (unicodeChar & android.view.KeyCharacterMap.COMBINING_ACCENT) != 0) {
            return false;
        }
        searchInput.requestFocus();
        searchInput.append(String.valueOf((char) unicodeChar));
        return true;
    }

    /** The view focus should jump to when the user arrows up out of the top of
     *  the panel (the chat input). */
    public void setTopExitTarget(final View view) {
        this.topExitTarget = view;
    }

    @Override
    public boolean dispatchKeyEvent(final android.view.KeyEvent event) {
        // Arrow navigation is handled declaratively in focusSearch() so the
        // framework moves focus itself (and leaves touch mode, so highlights
        // show). Here we only redirect typing into the search filter while the
        // user is browsing the grid.
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
            final boolean searchFocused = searchInput != null && searchInput.hasFocus();
            final View focused = findFocus();
            // At the very top of the grid (e.g. the first row of the Recent
            // category) Up must hop to the search field. We handle it here,
            // before RecyclerView tries to scroll up to the non-focusable
            // category header and recycles the focused cell — which would lose
            // focus entirely and let it escape the panel.
            if (event.getKeyCode() == android.view.KeyEvent.KEYCODE_DPAD_UP
                    && grid != null
                    && grid.hasFocus()
                    && focused != null) {
                final View upInGrid =
                        android.view.FocusFinder.getInstance()
                                .findNextFocus(grid, focused, View.FOCUS_UP);
                if (upInGrid == null && !grid.canScrollVertically(-1)) {
                    if (focusSearchField()) {
                        return true;
                    }
                }
            }
            // Grid-aware arrow navigation: Up/Down move a whole row, Left/Right
            // one cell — matching the 8-column layout instead of FocusFinder's
            // sequential/diagonal pick. Runs after the top-row Up→search hop
            // above, so climbing out of the grid still works.
            if (!searchFocused
                    && grid != null
                    && grid.hasFocus()
                    && focused != null) {
                final int gridDir = gridDirectionFor(event.getKeyCode());
                if (gridDir != -1 && moveGridFocus(gridDir)) {
                    return true;
                }
            }
            // Up from the search field leaves the panel for the chat input.
            if (searchFocused
                    && event.getKeyCode() == android.view.KeyEvent.KEYCODE_DPAD_UP
                    && topExitTarget != null) {
                topExitTarget.requestFocus();
                return true;
            }
            // Backspace while browsing the grid edits the search filter too.
            if (!searchFocused
                    && event.getKeyCode() == android.view.KeyEvent.KEYCODE_DEL
                    && backspaceToSearch()) {
                return true;
            }
            if (!searchFocused && typeToSearch(event)) {
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /** Backspace while browsing the grid: if the search bar has a term, delete
     *  from it; otherwise backspace the chat input (via the backspace listener),
     *  exactly like the on-screen backspace button. */
    public boolean backspaceToSearch() {
        if (searchInput == null || searchInput.getVisibility() != View.VISIBLE) {
            return false;
        }
        final android.text.Editable e = searchInput.getText();
        final int len = e.length();
        if (len > 0) {
            // There is a search term → edit the search bar.
            searchInput.requestFocus();
            e.delete(previousEmojiBoundary(e, len), len);
            return true;
        }
        // No search term → backspace the chat input instead.
        if (onBackspaceListener != null) {
            onBackspaceListener.run();
            return true;
        }
        return false;
    }

    @Override
    public View focusSearch(final View focused, final int direction) {
        if (focused == null) {
            return super.focusSearch(focused, direction);
        }
        // Prefer any focusable target inside the panel (search field ↔ grid
        // cells). FocusFinder scoped to the panel never returns chat views.
        final View within =
                android.view.FocusFinder.getInstance().findNextFocus(this, focused, direction);
        if (within != null) {
            return within;
        }
        // Nothing left inside the panel in that direction.
        if (direction == View.FOCUS_UP && topExitTarget != null) {
            return topExitTarget; // leave the top of the panel → chat input
        }
        // Down / sideways at the boundary: stay put, never escape into the chat.
        return focused;
    }

    /** Move keyboard focus to the first focusable (emoji) cell in the grid. */
    /** Focus the search field (e.g. arrowing down into the drawer from the chat
     *  input). Doesn't pop the soft keyboard — typing on a hardware keyboard
     *  goes straight into the search; ↓ from here drops into the grid. */
    public boolean focusSearchField() {
        if (searchInput == null || searchInput.getVisibility() != View.VISIBLE) {
            return false;
        }
        searchInput.requestFocus();
        return true;
    }

    public boolean focusFirstEmoji() {
        if (grid == null) {
            return false;
        }
        for (int i = 0; i < grid.getChildCount(); i++) {
            final View child = grid.getChildAt(i);
            if (child != null && child.isFocusable()) {
                child.requestFocus();
                return true;
            }
        }
        return false;
    }

    /** Number of emoji columns to show, derived from the screen width so the
     *  cells stay a comfortable size on phones, tablets and landscape rather
     *  than a hardcoded count. Clamped to [MIN, MAX]. */
    private int computeGridColumns() {
        final android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        final float widthDp = dm.widthPixels / dm.density;
        final int target = Math.round(widthDp / TARGET_CELL_DP);
        return Math.max(MIN_GRID_COLUMNS, Math.min(target, MAX_GRID_COLUMNS));
    }

    /** Map a D-pad key code to a View.FOCUS_* direction, or -1 if not an arrow. */
    private static int gridDirectionFor(final int keyCode) {
        switch (keyCode) {
            case android.view.KeyEvent.KEYCODE_DPAD_LEFT:
                return View.FOCUS_LEFT;
            case android.view.KeyEvent.KEYCODE_DPAD_RIGHT:
                return View.FOCUS_RIGHT;
            case android.view.KeyEvent.KEYCODE_DPAD_UP:
                return View.FOCUS_UP;
            case android.view.KeyEvent.KEYCODE_DPAD_DOWN:
                return View.FOCUS_DOWN;
            default:
                return -1;
        }
    }

    /** Whether the adapter item at {@code pos} is a category header (full-span,
     *  non-focusable) rather than an emoji cell. */
    private boolean isHeaderPos(final int pos) {
        if (isSearching) {
            return false;
        }
        if (pos < 0 || pos >= flatItems.size()) {
            return false;
        }
        final RecyclerView.LayoutManager lm =
                grid != null ? grid.getLayoutManager() : null;
        if (lm instanceof GridLayoutManager glm) {
            return glm.getSpanSizeLookup().getSpanSize(pos) == glm.getSpanCount();
        }
        return false;
    }

    /**
     * Move the keyboard highlight one grid step from the focused cell: Left/Right
     * walk a single column (never onto a header), Up/Down jump a full row by
     * landing on the next cell sharing the same column. Returns true when the key
     * was handled (including consumed-at-edge for Left/Right/Down so focus never
     * escapes the panel sideways/downward); Up at an edge is left unhandled so the
     * caller's top-row Up→search hop can run.
     */
    private boolean moveGridFocus(final int direction) {
        if (grid == null) {
            return false;
        }
        final View focused = grid.findFocus();
        if (focused == null) {
            return false;
        }
        final int pos = grid.getChildAdapterPosition(focused);
        if (pos == RecyclerView.NO_POSITION) {
            return false;
        }
        final RecyclerView.Adapter<?> a = grid.getAdapter();
        final RecyclerView.LayoutManager lm = grid.getLayoutManager();
        if (a == null || !(lm instanceof GridLayoutManager glm)) {
            return false;
        }
        final int count = a.getItemCount();
        final int span = glm.getSpanCount();
        final GridLayoutManager.SpanSizeLookup ssl = glm.getSpanSizeLookup();
        final int col = ssl.getSpanIndex(pos, span);
        int target = -1;
        switch (direction) {
            case View.FOCUS_LEFT:
                if (col > 0 && !isHeaderPos(pos - 1)) {
                    target = pos - 1;
                }
                break;
            case View.FOCUS_RIGHT:
                if (col < span - 1 && pos + 1 < count && !isHeaderPos(pos + 1)) {
                    target = pos + 1;
                }
                break;
            case View.FOCUS_DOWN:
                for (int q = pos + 1; q < count; q++) {
                    if (isHeaderPos(q)) {
                        continue;
                    }
                    if (ssl.getSpanIndex(q, span) == col) {
                        target = q;
                        break;
                    }
                }
                break;
            case View.FOCUS_UP:
                for (int q = pos - 1; q >= 0; q--) {
                    if (isHeaderPos(q)) {
                        continue;
                    }
                    if (ssl.getSpanIndex(q, span) == col) {
                        target = q;
                        break;
                    }
                }
                break;
            default:
                return false;
        }
        if (target < 0 || target >= count) {
            // No neighbour that way: swallow Left/Right/Down (stay in the grid);
            // let Up fall through so the top-row hop to the search field can run.
            return direction != View.FOCUS_UP;
        }
        focusGridPosition(target);
        return true;
    }

    /** Focus the cell at {@code target}, scrolling it into view first when it is
     *  not currently laid out. */
    private void focusGridPosition(final int target) {
        final RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(target);
        if (vh != null && vh.itemView.isFocusable()) {
            vh.itemView.setFocusableInTouchMode(true);
            vh.itemView.requestFocus();
            return;
        }
        grid.scrollToPosition(target);
        androidx.core.view.OneShotPreDrawListener.add(
                grid,
                () -> {
                    final RecyclerView.ViewHolder v =
                            grid.findViewHolderForAdapterPosition(target);
                    if (v != null && v.itemView.isFocusable()) {
                        v.itemView.setFocusableInTouchMode(true);
                        v.itemView.requestFocus();
                    }
                });
    }

    public void setOnSpaceListener(Runnable listener) {
        this.onSpaceListener = listener;
    }

    /** Hide the backspace and space buttons (e.g. when picker is used for reactions). */
    public void setEditingControlsVisible(final boolean visible) {
        if (backspaceBtn != null) backspaceBtn.setVisibility(visible ? VISIBLE : GONE);
        if (spaceBtn != null) spaceBtn.setVisibility(visible ? VISIBLE : GONE);
    }

    /** Clear search and reset to Recent (if has recents) or Smileys. */
    public void reset() {
        if (searchInput != null) searchInput.setText("");
        isSearching = false;
        loadSkinTone();
        loadRecents();
        buildFlatList();
        showCategory(recents.isEmpty() ? 1 : 0);
    }

    /** Re-read the stored skin tone + recents from prefs and rebuild the grid.
     *  Call this when the picker becomes visible so it reflects changes made
     *  elsewhere (e.g. in the reaction picker or quick-reaction float bar). */
    public void refreshFromPrefs() {
        loadSkinTone();
        loadRecents();
        if (!isSearching) buildFlatList();
    }

    public void setOnEmojiPickedListener(Consumer<String> listener) {
        this.onEmojiPickedListener = listener;
    }

    public void setOnBackspaceListener(Runnable listener) {
        this.onBackspaceListener = listener;
    }

    private void emitPicked(final String emoji) {
        addRecent(emoji);
        if (onEmojiPickedListener != null) onEmojiPickedListener.accept(emoji);
    }

    /** Extract emojis from arbitrary text and add each to the recents list. */
    public void recordEmojiUsage(final CharSequence text) {
        if (text == null || text.length() == 0) return;
        final java.util.List<String> found = extractEmojis(text.toString());
        if (found.isEmpty()) return;
        // Reverse so first emoji ends up at top of recents
        for (int i = found.size() - 1; i >= 0; i--) {
            final String e = canonicalizeEmoji(found.get(i));
            removeNormalizedMatches(normalizeForRecents(e));
            recents.add(0, e);
        }
        while (recents.size() > MAX_RECENTS) recents.remove(recents.size() - 1);
        saveRecents();
        afterRecentsChanged();
    }

    private static java.util.List<String> extractEmojis(final String s) {
        final java.util.List<String> out = new java.util.ArrayList<>();
        final int len = s.length();
        int i = 0;
        while (i < len) {
            final int cp = s.codePointAt(i);
            if (isEmojiBase(cp)) {
                final StringBuilder sb = new StringBuilder();
                sb.appendCodePoint(cp);
                i += Character.charCount(cp);
                // Consume optional variation selector / skin tone + ZWJ sequences
                while (i < len) {
                    final int next = s.codePointAt(i);
                    if (next == 0xFE0F || (next >= 0x1F3FB && next <= 0x1F3FF)) {
                        sb.appendCodePoint(next);
                        i += Character.charCount(next);
                    } else if (next == 0x200D && i + Character.charCount(next) < len) {
                        final int after = s.codePointAt(i + Character.charCount(next));
                        if (isEmojiBase(after)) {
                            sb.appendCodePoint(next);
                            i += Character.charCount(next);
                        } else break;
                    } else break;
                }
                out.add(sb.toString());
            } else {
                i += Character.charCount(cp);
            }
        }
        return out;
    }

    private static boolean isEmojiBase(final int cp) {
        // Common emoji ranges covering our curated catalog
        return (cp >= 0x1F300 && cp <= 0x1FAFF) // Misc Symbols and Pictographs, Emoticons, Transport, Supplemental, Extended-A
                || (cp >= 0x2600 && cp <= 0x27BF) // Misc Symbols, Dingbats
                || (cp >= 0x1F000 && cp <= 0x1F02F) // Mahjong
                || (cp >= 0x1F0A0 && cp <= 0x1F0FF) // Playing Cards
                || (cp >= 0x2300 && cp <= 0x23FF) // Misc Technical (⌚⌛⏰...)
                || (cp >= 0x2700 && cp <= 0x27BF) // Dingbats
                || (cp >= 0x2B00 && cp <= 0x2BFF) // Misc Symbols and Arrows
                || (cp >= 0x3030 && cp <= 0x303D) // wavy dash
                || cp == 0x203C || cp == 0x2049 // ‼ ⁉
                || (cp >= 0x20E0 && cp <= 0x20FF); // enclosing marks
    }

    private void loadRecents() {
        recents.clear();
        final SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(getContext());
        final String raw = p.getString(PREF_RECENTS, null);
        if (raw == null || raw.isEmpty()) return;
        boolean migrated = false;
        for (final String s : raw.split(RECENTS_SEP)) {
            if (s.isEmpty()) continue;
            final String c = canonicalizeEmoji(s);
            if (!c.equals(s)) migrated = true;
            recents.add(c);
        }
        if (migrated) saveRecents();
    }

    /** Fix malformed skin-toned sequences produced by earlier builds: a
     *  trailing FE0F after a skin-tone modifier is invalid because the
     *  modifier already implies emoji presentation, and some fonts render
     *  the sequence as two separate glyphs. */
    private static String canonicalizeEmoji(final String emoji) {
        return emoji.replaceAll("([\\x{1F3FB}-\\x{1F3FF}])\\x{FE0F}", "$1");
    }

    private void saveRecents() {
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < recents.size(); i++) {
            if (i > 0) sb.append(RECENTS_SEP);
            sb.append(recents.get(i));
        }
        PreferenceManager.getDefaultSharedPreferences(getContext())
                .edit().putString(PREF_RECENTS, sb.toString()).apply();
    }

    private void addRecent(final String emoji) {
        final String canonical = canonicalizeEmoji(emoji);
        removeNormalizedMatches(normalizeForRecents(canonical));
        recents.add(0, canonical);
        while (recents.size() > MAX_RECENTS) recents.remove(recents.size() - 1);
        saveRecents();
        afterRecentsChanged();
    }

    /** Strip only FE0F (variation selector) for recent-list de-duplication.
     *  Skin-tone modifiers are kept so each toned variant is its own entry. */
    private static String normalizeForRecents(final String emoji) {
        return emoji.replaceAll("\\x{FE0F}", "");
    }

    private void removeNormalizedMatches(final String key) {
        for (int i = recents.size() - 1; i >= 0; i--) {
            if (normalizeForRecents(recents.get(i)).equals(key)) recents.remove(i);
        }
    }

    private void afterRecentsChanged() {
        // Don't rebuild while picker is open — recents refresh on next open/reset
    }

    private void renderTabs() {
        tabsContainer.removeAllViews();
        final int total = catalog.getCategories().size() + 1; // +1 for Recent
        for (int i = 0; i < total; i++) {
            final int idx = i;
            final ImageView tab = new ImageView(getContext());
            tab.setImageResource(iconResFor(i == 0 ? RECENT_CATEGORY_NAME
                    : catalog.getCategories().get(i - 1).name));
            final int pad = dp(10);
            tab.setPadding(pad, pad, pad, pad);
            tab.setOnClickListener(v -> showCategory(idx));
            final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(44), dp(44));
            tabsContainer.addView(tab, lp);
        }
        updateTabHighlight();
    }

    private int iconResFor(final String name) {
        switch (name) {
            case RECENT_CATEGORY_NAME: return R.drawable.ic_cat_recent_24dp;
            case "Smileys": return R.drawable.ic_cat_smileys_24dp;
            case "Gestures": return R.drawable.ic_cat_gestures_24dp;
            case "Hearts": return R.drawable.ic_cat_hearts_24dp;
            case "Animals": return R.drawable.ic_cat_animals_24dp;
            case "Food": return R.drawable.ic_cat_food_24dp;
            case "Activities": return R.drawable.ic_cat_activities_24dp;
            case "Travel": return R.drawable.ic_cat_travel_24dp;
            case "Nature": return R.drawable.ic_cat_nature_24dp;
            case "Objects": return R.drawable.ic_cat_objects_24dp;
            case "Symbols": return R.drawable.ic_cat_symbols_24dp;
            default: return R.drawable.ic_cat_objects_24dp;
        }
    }

    private void scrollTabIntoView(final int index) {
        if (index < 0 || index >= tabsContainer.getChildCount()) return;
        final View tab = tabsContainer.getChildAt(index);
        final android.widget.HorizontalScrollView scrollView = findViewById(R.id.emoji_tabs_scroll);
        if (scrollView == null) return;
        scrollView.post(() -> {
            final int tabLeft = tab.getLeft();
            final int tabRight = tab.getRight();
            final int scrollX = scrollView.getScrollX();
            final int scrollWidth = scrollView.getWidth();
            if (tabLeft < scrollX) {
                scrollView.smoothScrollTo(tabLeft, 0);
            } else if (tabRight > scrollX + scrollWidth) {
                scrollView.smoothScrollTo(tabRight - scrollWidth, 0);
            }
        });
    }

    private void updateTabHighlight() {
        final int active = 0xFF00A884;
        for (int i = 0; i < tabsContainer.getChildCount(); i++) {
            final View tab = tabsContainer.getChildAt(i);
            if (tab instanceof ImageView) {
                if (i == activeCategory) {
                    ((ImageView) tab).setColorFilter(active);
                } else {
                    ((ImageView) tab).clearColorFilter();
                }
            }
            tab.setAlpha(i == activeCategory ? 1.0f : 0.6f);
        }
    }

    private void setupSwipeGesture() {
        grid.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
            private float startX, startY;
            private boolean tracking;

            @Override
            public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull android.view.MotionEvent e) {
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        startX = e.getX();
                        startY = e.getY();
                        tracking = true;
                        break;
                    case android.view.MotionEvent.ACTION_MOVE:
                        if (!tracking) break;
                        final float dx = e.getX() - startX;
                        final float dy = e.getY() - startY;
                        if (Math.abs(dx) > dp(40) && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                            tracking = false;
                            final int total = catalog.getCategories().size() + 1;
                            final int dir = dx < 0 ? 1 : -1;
                            final int next = (activeCategory + dir + total) % total;
                            switchCategoryAnimated(next, dir);
                            return true;
                        }
                        break;
                    case android.view.MotionEvent.ACTION_UP:
                    case android.view.MotionEvent.ACTION_CANCEL:
                        tracking = false;
                        break;
                }
                return false;
            }
        });
    }

    private void switchCategoryAnimated(final int next, final int dir) {
        final float slideOut = dir > 0 ? -grid.getWidth() * 0.12f : grid.getWidth() * 0.12f;
        grid.animate().translationX(slideOut).alpha(0f).setDuration(120).withEndAction(() -> {
            showCategory(next);
            grid.setTranslationX(-slideOut);
            grid.setAlpha(0f);
            grid.animate().translationX(0f).alpha(1f).setDuration(150).start();
        }).start();
    }

    private int recentSectionEnd = 0;

    private void buildFlatList() {
        flatItems.clear();
        categoryPositions.clear();
        final List<EmojiCatalog.Category> cats = catalog.getCategories();
        // Recents
        categoryPositions.add(flatItems.size());
        flatItems.add("\u0000" + RECENT_CATEGORY_NAME);
        flatItems.addAll(recents);
        recentSectionEnd = flatItems.size();
        // Real categories
        for (final EmojiCatalog.Category cat : cats) {
            categoryPositions.add(flatItems.size());
            flatItems.add("\u0000" + cat.name);
            flatItems.addAll(cat.emojis);
        }
        adapter.notifyDataSetChanged();
    }

    private void showCategory(final int index) {
        activeCategory = index;
        updateTabHighlight();
        scrollTabIntoView(index);
        if (isSearching) {
            // Tapping a category while a search is active clears the search and
            // jumps to that category. Clearing the field fires onSearchChanged("")
            // which rebuilds the grid and re-runs showCategory (now not
            // searching), performing the scroll below.
            if (searchInput != null) {
                searchInput.setText("");
                return;
            }
        }
        if (index >= 0 && index < categoryPositions.size()) {
            ((GridLayoutManager) grid.getLayoutManager())
                    .scrollToPositionWithOffset(categoryPositions.get(index), 0);
        }
    }

    private static final java.util.Map<String, String> DIGIT_ALIASES;
    static {
        final java.util.Map<String, String> m = new java.util.HashMap<>();
        m.put("0️⃣", "0"); m.put("1️⃣", "1"); m.put("2️⃣", "2"); m.put("3️⃣", "3");
        m.put("4️⃣", "4"); m.put("5️⃣", "5"); m.put("6️⃣", "6"); m.put("7️⃣", "7");
        m.put("8️⃣", "8"); m.put("9️⃣", "9"); m.put("🔟", "10");
        m.put("#️⃣", "#"); m.put("*️⃣", "*");
        DIGIT_ALIASES = java.util.Collections.unmodifiableMap(m);
    }

    private void onSearchChanged(final String q) {
        final String query = q.trim().toLowerCase();
        if (query.isEmpty()) {
            isSearching = false;
            buildFlatList();
            showCategory(activeCategory);
            return;
        }
        isSearching = true;
        final String[] words = query.split("\\s+");
        final Map<String, String> tags = catalog.getTags();
        final LinkedHashSet<String> results = new LinkedHashSet<>();
        // Exact: all words match (also check digit aliases)
        for (Map.Entry<String, String> e : tags.entrySet()) {
            final String t = e.getValue();
            final String alias = DIGIT_ALIASES.getOrDefault(e.getKey(), "");
            boolean all = true;
            for (String w : words) {
                if (!t.contains(w) && !alias.startsWith(w)) { all = false; break; }
            }
            if (all) results.add(e.getKey());
        }
        // Partial fallback
        if (results.size() < 5) {
            for (Map.Entry<String, String> e : tags.entrySet()) {
                final String t = e.getValue();
                final String alias = DIGIT_ALIASES.getOrDefault(e.getKey(), "");
                for (String w : words) {
                    if (t.contains(w) || alias.startsWith(w)) { results.add(e.getKey()); break; }
                }
            }
        }
        currentEmojis = new ArrayList<>(results);
        adapter.notifyDataSetChanged();
        grid.scrollToPosition(0);
    }

    private void loadSkinTone() {
        final SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(getContext());
        skinTone = p.getString(PREF_SKIN_TONE, null);
    }

    private void saveSkinTone(final String tone) {
        skinTone = tone;
        final SharedPreferences.Editor e = PreferenceManager.getDefaultSharedPreferences(getContext()).edit();
        if (tone == null) e.remove(PREF_SKIN_TONE); else e.putString(PREF_SKIN_TONE, tone);
        e.apply();
    }

    private String applySkinTone(final String emoji) {
        return applySkinTone(emoji, skinTone);
    }

    static String applySkinTone(final String emoji, final String tone) {
        if (tone == null) return emoji;
        final String base = stripSkinTone(emoji);
        if (!SKIN_TONE_BASE.contains(base)) return emoji;
        final int first = base.codePointAt(0);
        // Emit base + tone only — any trailing FE0F in the base is dropped
        // because the skin tone modifier already implies emoji presentation.
        return new String(Character.toChars(first)) + tone;
    }

    static String stripSkinTone(final String emoji) {
        return emoji.replaceAll("[\\x{1F3FB}-\\x{1F3FF}]", "");
    }

    static boolean hasSkinTones(final String emoji) {
        return SKIN_TONE_BASE.contains(stripSkinTone(emoji));
    }

    /** Start index of the grapheme cluster ending at {@code end}. Groups an
     *  emoji base with trailing FE0F / skin-tone modifiers and joined ZWJ
     *  sequences so backspace deletes the whole emoji in one tap. */
    public static int previousEmojiBoundary(final CharSequence s, final int end) {
        if (end <= 0) return 0;
        int i = Character.offsetByCodePoints(s, end, -1);
        int cp = Character.codePointAt(s, i);
        // If the last code point is a modifier (FE0F / skin tone), also take the base before it.
        if ((cp == 0xFE0F || (cp >= 0x1F3FB && cp <= 0x1F3FF)) && i > 0) {
            i = Character.offsetByCodePoints(s, i, -1);
        }
        // While the preceding code point is a ZWJ, extend to include the joined segment.
        while (i > 0) {
            final int zwjIdx = Character.offsetByCodePoints(s, i, -1);
            if (Character.codePointAt(s, zwjIdx) != 0x200D) break;
            if (zwjIdx == 0) { i = 0; break; }
            int pIdx = Character.offsetByCodePoints(s, zwjIdx, -1);
            final int pCp = Character.codePointAt(s, pIdx);
            if ((pCp == 0xFE0F || (pCp >= 0x1F3FB && pCp <= 0x1F3FF)) && pIdx > 0) {
                pIdx = Character.offsetByCodePoints(s, pIdx, -1);
            }
            i = pIdx;
        }
        return i;
    }

    private void showSkinTonePopup(final String emoji, final View anchor) {
        final String base = stripSkinTone(emoji);
        final int first = base.codePointAt(0);
        final String[] variants = new String[1 + SKIN_TONES.length];
        variants[0] = base;
        for (int i = 0; i < SKIN_TONES.length; i++) {
            variants[i + 1] = new String(Character.toChars(first)) + SKIN_TONES[i];
        }

        final LinearLayout container = new LinearLayout(getContext());
        container.setOrientation(LinearLayout.HORIZONTAL);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xEE202020);
        bg.setCornerRadius(dp(12));
        container.setBackground(bg);
        final int p = dp(4);
        container.setPadding(p, p, p, p);

        final PopupWindow popup = new PopupWindow(container,
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setElevation(dp(6));

        for (int i = 0; i < variants.length; i++) {
            final int idx = i;
            final TextView tv = new TextView(getContext());
            tv.setText(variants[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(8), dp(6), dp(8), dp(6));
            tv.setOnClickListener(v -> {
                final String chosen = variants[idx];
                saveSkinTone(idx == 0 ? null : SKIN_TONES[idx - 1]);
                adapter.notifyDataSetChanged();
                popup.dismiss();
                emitPicked(chosen);
            });
            container.addView(tv);
        }

        final int[] loc = new int[2];
        anchor.getLocationOnScreen(loc);
        container.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY,
                loc[0] - dp(4),
                loc[1] - container.getMeasuredHeight() - dp(4));
    }

    private int dp(final int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private static final int TYPE_EMOJI = 0;
    private static final int TYPE_HEADER = 1;

    private class EmojiAdapter extends RecyclerView.Adapter<EmojiVH> {
        @Override public int getItemViewType(int position) {
            final List<Object> items = isSearching ? new ArrayList<>(currentEmojis) : flatItems;
            if (position < items.size()) {
                final Object item = items.get(position);
                if (item instanceof String s && s.startsWith("\u0000")) return TYPE_HEADER;
            }
            return TYPE_EMOJI;
        }

        @NonNull @Override
        public EmojiVH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            final TextView tv = new TextView(parent.getContext());
            if (viewType == TYPE_HEADER) {
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                tv.setTypeface(null, android.graphics.Typeface.BOLD);
                tv.setTextColor(com.google.android.material.color.MaterialColors.getColor(
                        parent, com.google.android.material.R.attr.colorOnSurfaceVariant));
                tv.setPadding(dp(8), dp(12), dp(8), dp(4));
                tv.setLayoutParams(new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                // Category titles ("Recent", "Smileys", …) are never a D-pad stop.
                tv.setFocusable(false);
                tv.setFocusableInTouchMode(false);
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    tv.setDefaultFocusHighlightEnabled(false);
                }
            } else {
                tv.setGravity(Gravity.CENTER);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
                final int w = parent.getMeasuredWidth() / gridColumns;
                tv.setLayoutParams(new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, w > 0 ? w : dp(44)));
                tv.setBackgroundResource(android.R.drawable.list_selector_background);
                // D-pad reachable: arrow keys move across the grid, Enter picks
                // (the selector background also shows the focused cell).
                tv.setFocusable(true);
                // Only make the cell focusable-in-touch-mode WHILE it holds the
                // keyboard highlight: a FIT view keeps its focus when a background
                // tap enters touch mode (so the highlight survives), but staying
                // non-FIT the rest of the time means a normal tap inserts on the
                // first press (FIT views otherwise eat the first tap to focus).
                tv.setOnFocusChangeListener((v, hasFocus) -> v.setFocusableInTouchMode(hasFocus));
            }
            return new EmojiVH(tv);
        }

        @Override
        public void onBindViewHolder(@NonNull EmojiVH h, int position) {
            final List<Object> items = isSearching ? new ArrayList<>(currentEmojis) : flatItems;
            if (position >= items.size()) return;
            final Object item = items.get(position);
            final TextView tv = (TextView) h.itemView;
            if (item instanceof String s && s.startsWith("\u0000")) {
                tv.setText(s.substring(1));
                tv.setOnClickListener(null);
                tv.setOnLongClickListener(null);
            } else {
                final String emoji = (String) item;
                // Recents preserve their stored tone; catalog entries adopt the current tone.
                final boolean isRecent = !isSearching && position < recentSectionEnd;
                final String displayed = isRecent ? emoji : applySkinTone(emoji);
                tv.setText(displayed);
                tv.setOnClickListener(v -> {
                    // A finger tap (cell not focused) inserts and clears any
                    // keyboard highlight. Keyboard activation goes through the
                    // key listener below instead, which keeps the highlight.
                    if (v.isFocused()) {
                        emitPicked(displayed);
                        return;
                    }
                    final View focused = grid != null ? grid.findFocus() : null;
                    emitPicked(displayed);
                    if (focused != null) {
                        focused.setFocusableInTouchMode(false);
                        focused.clearFocus();
                    }
                });
                tv.setOnKeyListener((v, keyCode, event) -> {
                    // Enter / Space / center insert the emoji and KEEP the
                    // highlight where it is (focus stays on the cell).
                    if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                            && (keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER
                                    || keyCode == android.view.KeyEvent.KEYCODE_ENTER
                                    || keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
                                    || keyCode == android.view.KeyEvent.KEYCODE_SPACE)) {
                        emitPicked(displayed);
                        return true;
                    }
                    return false;
                });
                if (hasSkinTones(emoji)) {
                    tv.setOnLongClickListener(v -> { showSkinTonePopup(emoji, v); return true; });
                } else {
                    tv.setOnLongClickListener(null);
                }
            }
        }

        @Override public int getItemCount() {
            return isSearching ? currentEmojis.size() : flatItems.size();
        }
    }

    private static class EmojiVH extends RecyclerView.ViewHolder {
        EmojiVH(@NonNull View itemView) { super(itemView); }
    }
}
