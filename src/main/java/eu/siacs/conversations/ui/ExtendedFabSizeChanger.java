package eu.siacs.conversations.ui;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.floatingactionbutton.FloatingActionButton;

public class ExtendedFabSizeChanger extends RecyclerView.OnScrollListener {

    private final FloatingActionButton floatingActionButton;

    private ExtendedFabSizeChanger(final FloatingActionButton floatingActionButton) {
        this.floatingActionButton = floatingActionButton;
    }

    @Override
    public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
        super.onScrolled(recyclerView, dx, dy);
        if (dy > 0) {
            floatingActionButton.hide();
        } else if (dy < 0) {
            floatingActionButton.show();
        }
    }

    public static RecyclerView.OnScrollListener of(final FloatingActionButton fab) {
        return new ExtendedFabSizeChanger(fab);
    }
}
