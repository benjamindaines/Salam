package eu.siacs.conversations.ui.adapter;

import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.constraintlayout.helper.widget.Flow;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.databinding.DataBindingUtil;
import eu.siacs.conversations.AppSettings;
import eu.siacs.conversations.Config;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ItemContactBinding;
import eu.siacs.conversations.entities.Contact;
import eu.siacs.conversations.entities.ListItem;
import eu.siacs.conversations.ui.BlocklistActivity;
import eu.siacs.conversations.ui.XmppActivity;
import eu.siacs.conversations.ui.util.AvatarWorkerTask;
import eu.siacs.conversations.utils.IrregularUnicodeDetector;
import eu.siacs.conversations.xmpp.Jid;
import im.conversations.android.model.DynamicTag;
import java.util.List;
import java.util.function.Consumer;

public class ListItemAdapter extends ArrayAdapter<ListItem> {

    protected XmppActivity activity;
    private boolean showDynamicTags = false;
    private boolean showPresenceDots = true;
    private boolean showAccountBadge = false;

    /** New-chat picker turns this on to tag each contact with its account. */
    public void setShowAccountBadge(final boolean show) {
        this.showAccountBadge = show;
    }
    private final Consumer<DynamicTag> mOnTagClickedListener;
    private final boolean isBlockNoteworthy;

    public ListItemAdapter(final XmppActivity activity, final List<ListItem> objects) {
        this(activity, objects, null);
    }

    public ListItemAdapter(
            final XmppActivity activity,
            final List<ListItem> objects,
            final Consumer<DynamicTag> onTagClickedListener) {
        super(activity, 0, objects);
        this.activity = activity;
        this.mOnTagClickedListener = onTagClickedListener;
        this.isBlockNoteworthy = !(activity instanceof BlocklistActivity);
    }

    public void refreshSettings() {
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(activity);
        this.showDynamicTags = preferences.getBoolean(AppSettings.SHOW_DYNAMIC_TAGS, false);
        this.showPresenceDots = preferences.getBoolean(AppSettings.SHOW_PRESENCE_DOTS, true);
    }

    @NonNull
    @Override
    public View getView(int position, View view, @NonNull ViewGroup parent) {
        LayoutInflater inflater = activity.getLayoutInflater();
        final ListItem item = getItem(position);
        ViewHolder viewHolder;
        if (view == null) {
            final ItemContactBinding binding =
                    DataBindingUtil.inflate(inflater, R.layout.item_contact, parent, false);
            viewHolder = ViewHolder.get(binding);
            view = binding.getRoot();
        } else {
            viewHolder = (ViewHolder) view.getTag();
        }
        if (view.isActivated()) {
            Log.d(Config.LOGTAG, "item " + item.getDisplayName() + " is activated");
        }
        // view.setBackground(StyledAttributes.getDrawable(view.getContext(),R.attr.list_item_background));
        final var tags = item.getTags();
        if ((isBlockNoteworthy && Contact.isNoteworthy(tags)) || this.showDynamicTags) {
            UserAdapter.setHats(viewHolder.tags, tags, mOnTagClickedListener);
        } else {
            viewHolder.tags.setVisibility(View.GONE);
        }
        final Jid jid = item.getAddress();
        if (jid != null) {
            viewHolder.jid.setVisibility(View.VISIBLE);
            viewHolder.jid.setText(IrregularUnicodeDetector.style(activity, jid));
        } else {
            viewHolder.jid.setVisibility(View.GONE);
        }

        // LTR mark so RTL (e.g. Arabic) display names stay left-aligned like the
        // chat list, instead of jumping to the right edge of the row.
        viewHolder.name.setText("‎" + item.getDisplayName());
        // Owning account, floated to the right edge of the name row (XEP-0392
        // coloured) when this is the new-chat picker with 2+ accounts enabled.
        final eu.siacs.conversations.entities.Account itemAccount;
        if (item instanceof Contact contact) {
            itemAccount = contact.getAccount();
        } else if (item instanceof im.conversations.android.model.Bookmark bookmark) {
            itemAccount = bookmark.getAccount();
        } else {
            itemAccount = null;
        }
        boolean showBadge = false;
        if (showAccountBadge && itemAccount != null
                && activity.xmppConnectionService != null) {
            int enabled = 0;
            for (final var a : activity.xmppConnectionService.getAccounts()) {
                if (a.isEnabled()) enabled++;
            }
            if (enabled > 1) {
                final String fullJid = itemAccount.getJid().asBareJid().toString();
                viewHolder.account.setText(
                        activity.xmppConnectionService.getAccountLabel(itemAccount));
                viewHolder.account.setTextColor(
                        eu.siacs.conversations.utils.XEP0392Helper.rgbFromNick(fullJid));
                viewHolder.account.setVisibility(View.VISIBLE);
                showBadge = true;
            }
        }
        if (!showBadge) {
            viewHolder.account.setVisibility(View.GONE);
        }
        AvatarWorkerTask.loadAvatar(item, viewHolder.avatar, R.dimen.avatar);
        // Presence dot
        if (showPresenceDots && item instanceof Contact contact) {
            final int dotRes = eu.siacs.conversations.utils.UIHelper.presenceDotDrawable(contact.getShownStatus());
            if (dotRes != 0) {
                viewHolder.presenceDot.setBackgroundResource(dotRes);
                viewHolder.presenceDot.setVisibility(View.VISIBLE);
            } else {
                viewHolder.presenceDot.setVisibility(View.GONE);
            }
        } else {
            viewHolder.presenceDot.setVisibility(View.GONE);
        }
        return view;
    }

    private static class ViewHolder {
        private TextView name;
        private TextView account;
        private TextView jid;
        private ImageView avatar;
        private ConstraintLayout tags;
        private Flow flowWidget;
        private View presenceDot;

        private ViewHolder() {}

        public static ViewHolder get(final ItemContactBinding binding) {
            ViewHolder viewHolder = new ViewHolder();
            viewHolder.name = binding.contactDisplayName;
            viewHolder.account = binding.contactAccount;
            viewHolder.jid = binding.contactJid;
            viewHolder.avatar = binding.contactPhoto;
            viewHolder.tags = binding.tags;
            viewHolder.flowWidget = binding.flowWidget;
            viewHolder.presenceDot = binding.presenceDot;
            binding.getRoot().setTag(viewHolder);
            return viewHolder;
        }
    }
}
