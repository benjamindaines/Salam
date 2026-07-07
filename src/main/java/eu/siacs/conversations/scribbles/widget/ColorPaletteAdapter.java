package eu.siacs.conversations.scribbles.widget;

import android.graphics.PorterDuff;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import eu.siacs.conversations.R;

public class ColorPaletteAdapter extends RecyclerView.Adapter<ColorPaletteAdapter.ColorViewHolder> {

  private static final int MAX_PALETTE_SIZE = 6;

  private final List<Integer> colors = new ArrayList<>();

  private EventListener eventListener;

  @Override
  public @NonNull ColorViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
    return new ColorViewHolder(
        LayoutInflater.from(parent.getContext()).inflate(R.layout.item_color, parent, false));
  }

  @Override
  public void onBindViewHolder(@NonNull ColorViewHolder holder, int position) {
    holder.bind(colors.get(position), eventListener);
  }

  @Override
  public int getItemCount() {
    return colors.size();
  }

  public void setColors(@NonNull Collection<Integer> newColors) {
    List<Integer> incoming = new ArrayList<>(newColors);
    if (incoming.size() > MAX_PALETTE_SIZE) {
      incoming = incoming.subList(0, MAX_PALETTE_SIZE);
    }
    if (!colors.equals(incoming)) {
      colors.clear();
      colors.addAll(incoming);
      notifyDataSetChanged();
    }
  }

  public void setEventListener(@Nullable EventListener eventListener) {
    this.eventListener = eventListener;

    notifyDataSetChanged();
  }

  public interface EventListener {
    void onColorSelected(int color);
  }

  static class ColorViewHolder extends RecyclerView.ViewHolder {

    final ImageView foreground;

    ColorViewHolder(View itemView) {
      super(itemView);
      foreground = itemView.findViewById(R.id.palette_item_foreground);
    }

    void bind(int color, @Nullable EventListener eventListener) {
      foreground.setColorFilter(color, PorterDuff.Mode.SRC_IN);

      if (eventListener != null) {
        itemView.setOnClickListener(v -> eventListener.onColorSelected(color));
      }
    }
  }
}
