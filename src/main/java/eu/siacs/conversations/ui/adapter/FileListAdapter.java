package eu.siacs.conversations.ui.adapter;

import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import android.content.res.ColorStateList;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.color.MaterialColors;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import eu.siacs.conversations.R;
import eu.siacs.conversations.ui.util.Attachment;
import eu.siacs.conversations.ui.util.ViewUtil;
import eu.siacs.conversations.ui.XmppActivity;

public class FileListAdapter extends RecyclerView.Adapter<FileListAdapter.FileViewHolder> {

    public interface OnFileClickListener {
        void onFileClicked(int position, Attachment attachment);
    }

    public interface OnFileLongClickListener {
        boolean onFileLongClicked(int position, Attachment attachment, View view);
    }

    private final ArrayList<Attachment> attachments = new ArrayList<>();
    private final XmppActivity activity;
    private OnFileClickListener clickListener;
    private OnFileLongClickListener longClickListener;

    public FileListAdapter(XmppActivity activity) {
        this.activity = activity;
    }

    public void setOnFileClickListener(OnFileClickListener listener) {
        this.clickListener = listener;
    }

    public void setOnFileLongClickListener(OnFileLongClickListener listener) {
        this.longClickListener = listener;
    }

    public List<Attachment> getAttachments() {
        return attachments;
    }

    public void setAttachments(List<Attachment> attachments) {
        this.attachments.clear();
        this.attachments.addAll(attachments);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public FileViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        final View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_file_list, parent, false);
        // The item embeds an optional date header above the file card. Suppress
        // the item-wide focus highlight (it covered the header too) — the card's
        // own foreground shows the D-pad highlight on just the card instead.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            view.setDefaultFocusHighlightEnabled(false);
        }
        return new FileViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull FileViewHolder holder, int position) {
        final Attachment attachment = attachments.get(position);

        // Date header
        final long curTs = getTimestamp(attachment);
        if (position == 0) {
            holder.dateHeader.setVisibility(View.VISIBLE);
            holder.dateHeader.setText(formatSectionDate(curTs));
        } else {
            final long prevTs = getTimestamp(attachments.get(position - 1));
            if (!isSameDay(prevTs, curTs)) {
                holder.dateHeader.setVisibility(View.VISIBLE);
                holder.dateHeader.setText(formatSectionDate(curTs));
            } else {
                holder.dateHeader.setVisibility(View.GONE);
            }
        }

        holder.icon.setImageResource(MediaAdapter.getImageDrawable(attachment));

        // Apply sent/received bubble color
        final boolean received = attachment.isReceived();
        final int bgAttr = received
                ? com.google.android.material.R.attr.colorTertiaryContainer
                : com.google.android.material.R.attr.colorSecondaryContainer;
        final int textAttr = received
                ? com.google.android.material.R.attr.colorOnTertiaryContainer
                : com.google.android.material.R.attr.colorOnSecondaryContainer;
        final int bgColor = MaterialColors.getColor(holder.card, bgAttr);
        final int textColor = MaterialColors.getColor(holder.card, textAttr);
        holder.card.setBackgroundTintList(ColorStateList.valueOf(bgColor));
        holder.name.setTextColor(textColor);
        holder.info.setTextColor(textColor);
        holder.icon.setImageTintList(ColorStateList.valueOf(textColor));

        final String path = attachment.getUri() != null ? attachment.getUri().getPath() : null;
        String fileName = null;
        long fileSize = 0;
        if (path != null) {
            final File file = new File(path);
            fileName = file.getName();
            if (file.exists()) {
                fileSize = file.length();
            }
        }
        if (fileName == null || fileName.isEmpty()) {
            fileName = attachment.getMime() != null ? attachment.getMime() : "Unknown";
        }

        holder.name.setText(fileName);
        holder.name.setSelected(true);

        final String mime = attachment.getMime() != null ? attachment.getMime() : "";
        final String sizeStr = fileSize > 0
                ? Formatter.formatShortFileSize(activity, fileSize)
                : "";
        if (!sizeStr.isEmpty()) {
            holder.info.setText(sizeStr + " \u00B7 " + mime);
        } else {
            holder.info.setText(mime);
        }

        holder.itemView.setOnClickListener(v -> {
            if (clickListener != null) {
                clickListener.onFileClicked(position, attachment);
            } else {
                ViewUtil.view(activity, attachment);
            }
        });

        holder.itemView.setOnLongClickListener(v -> {
            if (longClickListener != null) {
                return longClickListener.onFileLongClicked(position, attachment, v);
            }
            return false;
        });
    }

    @Override
    public int getItemCount() {
        return attachments.size();
    }

    private long getTimestamp(Attachment attachment) {
        if (attachment.getUri() != null && attachment.getUri().getPath() != null) {
            final File f = new File(attachment.getUri().getPath());
            if (f.exists()) return f.lastModified();
        }
        return 0;
    }

    private boolean isSameDay(long ts1, long ts2) {
        final Calendar c1 = Calendar.getInstance();
        final Calendar c2 = Calendar.getInstance();
        c1.setTimeInMillis(ts1);
        c2.setTimeInMillis(ts2);
        return c1.get(Calendar.YEAR) == c2.get(Calendar.YEAR)
                && c1.get(Calendar.DAY_OF_YEAR) == c2.get(Calendar.DAY_OF_YEAR);
    }

    private String formatSectionDate(long timestamp) {
        if (timestamp == 0) return "";
        final Calendar now = Calendar.getInstance();
        final Calendar date = Calendar.getInstance();
        date.setTimeInMillis(timestamp);
        if (isSameDay(now.getTimeInMillis(), timestamp)) return "Today";
        now.add(Calendar.DAY_OF_YEAR, -1);
        if (isSameDay(now.getTimeInMillis(), timestamp)) return "Yesterday";
        return new SimpleDateFormat("MMMM d, yyyy", Locale.getDefault())
                .format(new Date(timestamp));
    }

    static class FileViewHolder extends RecyclerView.ViewHolder {
        final View card;
        final ImageView icon;
        final TextView name;
        final TextView info;
        final TextView dateHeader;

        FileViewHolder(View itemView) {
            super(itemView);
            card = itemView.findViewById(R.id.file_card);
            icon = itemView.findViewById(R.id.file_icon);
            name = itemView.findViewById(R.id.file_name);
            info = itemView.findViewById(R.id.file_info);
            dateHeader = itemView.findViewById(R.id.date_header);
        }
    }
}
