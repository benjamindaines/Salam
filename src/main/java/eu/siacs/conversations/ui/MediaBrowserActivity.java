package eu.siacs.conversations.ui;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.PopupMenu;

import androidx.annotation.NonNull;
import androidx.databinding.DataBindingUtil;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager.widget.PagerAdapter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ActivityMediaBrowserBinding;
import eu.siacs.conversations.entities.Account;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.Conversation;
import eu.siacs.conversations.ui.adapter.AudioListAdapter;
import eu.siacs.conversations.ui.adapter.FileListAdapter;
import eu.siacs.conversations.ui.adapter.MediaAdapter;
import eu.siacs.conversations.ui.interfaces.OnMediaLoaded;
import eu.siacs.conversations.ui.util.Attachment;
import eu.siacs.conversations.ui.util.GridManager;
import eu.siacs.conversations.xmpp.Jid;

public class MediaBrowserActivity extends XmppActivity implements OnMediaLoaded {

    private static final int TAB_COUNT = 4;
    private static final int TAB_MEDIA = 0;
    private static final int TAB_AUDIO = 1;
    private static final int TAB_DOCS = 2;
    private static final int TAB_MISC = 3;

    private ActivityMediaBrowserBinding binding;
    private List<Attachment> allAttachments = Collections.emptyList();
    private final MediaAdapter[] gridAdapters = new MediaAdapter[TAB_COUNT];
    private AudioListAdapter audioListAdapter;
    private final FileListAdapter[] fileListAdapters = new FileListAdapter[TAB_COUNT];

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        this.binding = DataBindingUtil.setContentView(this, R.layout.activity_media_browser);
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());
        setSupportActionBar(binding.toolbar);
        configureActionBar(getSupportActionBar());
        applyChatWallpaper(binding.viewPager);

        for (int i = 0; i < TAB_COUNT; i++) {
            gridAdapters[i] = new MediaAdapter(this, R.dimen.media_size);
            final int tabIndex = i;
            gridAdapters[i].setOnMediaClickListener((position, attachment) -> {
                final String mime = attachment.getMime() != null ? attachment.getMime() : "";
                if (mime.startsWith("image/") || mime.startsWith("video/")) {
                    launchMediaViewer(tabIndex, position);
                } else {
                    eu.siacs.conversations.ui.util.ViewUtil.view(this, attachment);
                }
            });
            gridAdapters[i].setOnMediaLongClickListener((position, attachment, view) -> {
                showJumpToChat(attachment, view);
                return true;
            });
        }
        for (int tab : new int[]{TAB_DOCS, TAB_MISC}) {
            fileListAdapters[tab] = new FileListAdapter(this);
            fileListAdapters[tab].setOnFileClickListener((position, attachment) ->
                    eu.siacs.conversations.ui.util.ViewUtil.view(this, attachment));
            fileListAdapters[tab].setOnFileLongClickListener((position, attachment, view) -> {
                showJumpToChat(attachment, view);
                return true;
            });
        }
        audioListAdapter = new AudioListAdapter(this);
        audioListAdapter.setOnAudioLongClickListener((attachment, view) -> {
            showJumpToChat(attachment, view);
            return true;
        });
        // Left/right on a non-playing audio row switches tabs (keyboard/trackpad),
        // so a highlighted voice note doesn't trap horizontal navigation.
        audioListAdapter.setOnTabSwipeListener(direction -> {
            final var pagerAdapter = binding.viewPager.getAdapter();
            if (pagerAdapter == null) return;
            final int next = binding.viewPager.getCurrentItem() + direction;
            if (next >= 0 && next < pagerAdapter.getCount()) {
                binding.viewPager.setCurrentItem(next, true);
            }
        });

        final String[] tabTitles = {
                getString(R.string.tab_media),
                getString(R.string.tab_audio),
                getString(R.string.tab_docs),
                getString(R.string.tab_misc)
        };

        binding.viewPager.setAdapter(new PagerAdapter() {
            @Override
            public int getCount() {
                return TAB_COUNT;
            }

            @Override
            public boolean isViewFromObject(@NonNull View view, @NonNull Object object) {
                return view == object;
            }

            @NonNull
            @Override
            public Object instantiateItem(@NonNull ViewGroup container, int position) {
                final RecyclerView rv = new RecyclerView(MediaBrowserActivity.this);
                rv.setClipToPadding(false);
                // An EMPTY page (e.g. Docs/Misc with no items) otherwise takes
                // the system's default focus highlight over the whole page when
                // navigated to. Suppress it — item focus highlights are drawn per
                // row, not on the list itself.
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    rv.setDefaultFocusHighlightEnabled(false);
                }
                if (position == TAB_AUDIO) {
                    rv.setAdapter(audioListAdapter);
                    rv.setLayoutManager(
                            new androidx.recyclerview.widget.LinearLayoutManager(
                                    MediaBrowserActivity.this));
                } else if (position == TAB_DOCS || position == TAB_MISC) {
                    rv.setAdapter(fileListAdapters[position]);
                    rv.setLayoutManager(
                            new androidx.recyclerview.widget.LinearLayoutManager(
                                    MediaBrowserActivity.this));
                } else {
                    rv.setPadding(dpToPx(2), dpToPx(2), dpToPx(2), dpToPx(2));
                    rv.setAdapter(gridAdapters[position]);
                    GridManager.setupLayoutManager(
                            MediaBrowserActivity.this, rv, R.dimen.browser_media_size);
                    // Configure span lookup so date headers span full width
                    final MediaAdapter adapter = gridAdapters[position];
                    if (rv.getLayoutManager() instanceof androidx.recyclerview.widget.GridLayoutManager glm) {
                        adapter.configureSpanSizeLookup(glm);
                    }
                }
                container.addView(rv);
                return rv;
            }

            @Override
            public void destroyItem(@NonNull ViewGroup container, int position, @NonNull Object object) {
                container.removeView((View) object);
            }

            @Override
            public CharSequence getPageTitle(int position) {
                return tabTitles[position];
            }
        });

        binding.tabLayout.setupWithViewPager(binding.viewPager);

        // Audio now plays through VoiceNotePlaybackService (foreground + media
        // notification), so leaving the Audio tab no longer stops it — it keeps
        // playing under the notification, just like a chat voice note.
    }

    private int dpToPx(int dp) {
        return (int) (dp * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void refreshUiReal() {}

    @Override
    protected void onBackendConnected() {
        Intent intent = getIntent();
        String account = intent == null ? null : intent.getStringExtra("account");
        String jid = intent == null ? null : intent.getStringExtra("jid");
        if (account != null && jid != null) {
            final Account acct = xmppConnectionService.findAccountByUuid(account);
            if (acct != null) {
                final Contact contact = acct.getRoster().getContact(Jid.of(jid));
                audioListAdapter.setAvatarSources(acct, contact);
                final Conversation conv = xmppConnectionService.find(acct, Jid.of(jid));
                if (conv != null) {
                    audioListAdapter.setConversation(conv);
                }
            }
            xmppConnectionService.getAttachments(account, Jid.of(jid), 0, this);
        }
    }

    public static void launch(Context context, Contact contact) {
        launch(context, contact.getAccount(), contact.getAddress().asBareJid().toString());
    }

    public static void launch(Context context, Conversation conversation) {
        launch(
                context,
                conversation.getAccount(),
                conversation.getAddress().asBareJid().toString());
    }

    private static void launch(Context context, Account account, String jid) {
        final Intent intent = new Intent(context, MediaBrowserActivity.class);
        intent.putExtra("account", account.getUuid());
        intent.putExtra("jid", jid);
        context.startActivity(intent);
    }

    @Override
    public void onMediaLoaded(List<Attachment> attachments) {
        runOnUiThread(() -> {
            this.allAttachments = attachments;
            filterAll();
        });
    }

    private void launchMediaViewer(final int tabIndex, final int position) {
        final ArrayList<String> paths = new ArrayList<>();
        final ArrayList<String> mimes = new ArrayList<>();
        final ArrayList<String> uuids = new ArrayList<>();
        final var items = gridAdapters[tabIndex].getAttachments();
        for (final Attachment a : items) {
            final java.io.File file = new java.io.File(a.getUri().getPath());
            if (file.exists()) {
                paths.add(file.getAbsolutePath());
                mimes.add(a.getMime() != null ? a.getMime() : "*/*");
                uuids.add(a.getUuid() != null ? a.getUuid().toString() : "");
            }
        }
        final Intent intent = getIntent();
        final String account = intent != null ? intent.getStringExtra("account") : null;
        final String jid = intent != null ? intent.getStringExtra("jid") : null;
        MediaViewerActivity.launchFromFiles(this, paths, mimes, uuids, position, account, jid);
    }

    private void showJumpToChat(Attachment attachment, View anchor) {
        final PopupMenu popup = new PopupMenu(this, anchor);
        popup.getMenu().add(0, R.id.open_conversation, 0, R.string.view_conversation);
        popup.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.open_conversation) {
                navigateToMessage(attachment);
                return true;
            }
            return false;
        });
        popup.show();
    }

    private void navigateToMessage(Attachment attachment) {
        final Intent intent = getIntent();
        final String account = intent != null ? intent.getStringExtra("account") : null;
        final String jid = intent != null ? intent.getStringExtra("jid") : null;
        if (account == null || jid == null || xmppConnectionService == null) return;

        final Account acc = xmppConnectionService.findAccountByUuid(account);
        if (acc == null) return;

        final Conversation conversation = xmppConnectionService.find(acc, Jid.of(jid));
        if (conversation == null) return;

        final Intent navIntent = new Intent(this, ConversationsActivity.class);
        navIntent.setAction(ConversationsActivity.ACTION_VIEW_CONVERSATION);
        navIntent.putExtra(ConversationsActivity.EXTRA_CONVERSATION, conversation.getUuid());
        navIntent.putExtra(ConversationsActivity.EXTRA_HIGHLIGHT_MESSAGE, attachment.getUuid().toString());
        navIntent.setFlags(navIntent.getFlags() | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(navIntent);
        finish();
    }

    private static boolean isDocument(final String mime) {
        return mime.equals("application/pdf")
                || mime.equals("application/msword")
                || mime.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                || mime.equals("application/vnd.ms-excel")
                || mime.equals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                || mime.equals("application/vnd.ms-powerpoint")
                || mime.equals("application/vnd.openxmlformats-officedocument.presentationml.presentation")
                || mime.equals("application/vnd.oasis.opendocument.text")
                || mime.equals("application/vnd.oasis.opendocument.spreadsheet")
                || mime.equals("application/vnd.oasis.opendocument.presentation");
    }

    private void filterAll() {
        final List<Attachment> media = new ArrayList<>();
        final List<Attachment> audio = new ArrayList<>();
        final List<Attachment> docs = new ArrayList<>();
        final List<Attachment> misc = new ArrayList<>();

        for (final Attachment a : allAttachments) {
            final String mime = a.getMime() != null ? a.getMime().toLowerCase() : "";
            final boolean isVoiceNote = a.getType() == Attachment.Type.RECORDING;

            if (mime.startsWith("image/") || mime.startsWith("video/")) {
                media.add(a);
            } else if (mime.startsWith("audio/") || isVoiceNote) {
                audio.add(a);
            } else if (isDocument(mime)) {
                docs.add(a);
            } else {
                misc.add(a);
            }
        }

        gridAdapters[TAB_MEDIA].setAttachments(media);
        audioListAdapter.setAttachments(audio);
        fileListAdapters[TAB_DOCS].setAttachments(docs);
        fileListAdapters[TAB_MISC].setAttachments(misc);
    }
}
