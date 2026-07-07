package eu.siacs.conversations.ui;

import android.content.Intent;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.databinding.DataBindingUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.common.base.Strings;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ActivityRejoinAnonymousBinding;
import eu.siacs.conversations.utils.AnonymousChatStore;
import java.util.List;

// Lists previously join chats for easy rejoin 
public class RejoinAnonymousActivity extends AppCompatActivity {

    private ActivityRejoinAnonymousBinding binding;

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        this.binding = DataBindingUtil.setContentView(this, R.layout.activity_rejoin_anonymous);
        setSupportActionBar(binding.toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle(R.string.anon_rejoin_title);
        }
        binding.list.setLayoutManager(new LinearLayoutManager(this));
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull final android.view.MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onResume() {
        super.onResume();
        final List<AnonymousChatStore.Entry> entries = AnonymousChatStore.list(this);
        if (entries.isEmpty()) {
            finish();
            return;
        }
        binding.list.setAdapter(new Adapter(entries));
    }

    private void rejoin(final AnonymousChatStore.Entry entry) {
        final Intent intent = new Intent(this, AnonymousJoinActivity.class);
        intent.putExtra(AnonymousJoinActivity.EXTRA_ROOM, entry.room);
        intent.putExtra(AnonymousJoinActivity.EXTRA_ANON_HOST, entry.anonHost);
        intent.putExtra(AnonymousJoinActivity.EXTRA_PASSWORD, entry.password);
        intent.putExtra(AnonymousJoinActivity.EXTRA_NICK, entry.nick);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
    }

    private static String roomDisplayName(final String room) {
        if (Strings.isNullOrEmpty(room)) {
            return "";
        }
        final int at = room.indexOf('@');
        return at > 0 ? room.substring(0, at) : room;
    }

    private final class Adapter extends RecyclerView.Adapter<Adapter.Holder> {

        private final List<AnonymousChatStore.Entry> entries;

        private Adapter(final List<AnonymousChatStore.Entry> entries) {
            this.entries = entries;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull final ViewGroup parent, final int viewType) {
            final View view =
                    LayoutInflater.from(parent.getContext())
                            .inflate(R.layout.item_anonymous_chat, parent, false);
            return new Holder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull final Holder holder, final int position) {
            final AnonymousChatStore.Entry entry = entries.get(position);
            holder.title.setText(roomDisplayName(entry.room));
            holder.address.setText(entry.room);
            final CharSequence when =
                    entry.lastJoined > 0
                            ? DateUtils.getRelativeTimeSpanString(entry.lastJoined)
                            : "";
            if (Strings.isNullOrEmpty(entry.nick)) {
                holder.meta.setText(when);
            } else {
                holder.meta.setText(
                        getString(R.string.anon_rejoin_meta, entry.nick, when));
            }
            holder.itemView.setOnClickListener(v -> rejoin(entry));
        }

        @Override
        public int getItemCount() {
            return entries.size();
        }

        final class Holder extends RecyclerView.ViewHolder {
            final TextView title;
            final TextView address;
            final TextView meta;

            Holder(final View itemView) {
                super(itemView);
                this.title = itemView.findViewById(R.id.room_title);
                this.address = itemView.findViewById(R.id.room_address);
                this.meta = itemView.findViewById(R.id.room_meta);
            }
        }
    }
}
