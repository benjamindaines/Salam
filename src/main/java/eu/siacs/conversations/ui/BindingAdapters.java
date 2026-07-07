package eu.siacs.conversations.ui;

import android.view.View;

import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.common.collect.Collections2;
import com.google.common.collect.ImmutableSet;

import eu.siacs.conversations.R;
import eu.siacs.conversations.entities.Reaction;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

public class BindingAdapters {

    public static void setReactionsOnReceived(
            final ChipGroup chipGroup,
            final Reaction.Aggregated reactions,
            final Consumer<Collection<String>> onModifiedReactions,
            final Function<String, Boolean> onDetailsClicked,
            final Runnable addReaction) {
        setReactions(
                chipGroup, reactions, true, onModifiedReactions, onDetailsClicked, addReaction);
    }

    public static void setReactionsOnSent(
            final ChipGroup chipGroup,
            final Reaction.Aggregated reactions,
            final Consumer<Collection<String>> onModifiedReactions,
            final Function<String, Boolean> onDetailsClicked) {
        setReactions(chipGroup, reactions, false, onModifiedReactions, onDetailsClicked, null);
    }

    private static void setReactions(
            final ChipGroup chipGroup,
            final Reaction.Aggregated aggregated,
            final boolean onReceived,
            final Consumer<Collection<String>> onModifiedReactions,
            final Function<String, Boolean> onDetailsClicked,
            final Runnable addReaction) {
        final var context = chipGroup.getContext();
        final List<Map.Entry<String, Integer>> reactions = aggregated.reactions;
        if (reactions == null || reactions.isEmpty()) {
            chipGroup.setVisibility(View.GONE);
        } else {
            chipGroup.removeAllViews();
            chipGroup.setVisibility(View.VISIBLE);
            for (final Map.Entry<String, Integer> reaction : reactions) {
                final var emoji = reaction.getKey();
                final var count = reaction.getValue();
                final Chip chip = new Chip(chipGroup.getContext());
                chip.setEnsureMinTouchTargetSize(false);
                chip.setChipStartPadding(0.0f);
                chip.setChipEndPadding(0.0f);
                if (count == 1) {
                    chip.setText(emoji);
                } else {
                    chip.setText(String.format(Locale.ENGLISH, "%s %d", emoji, count));
                }
                final boolean oneOfOurs = aggregated.ourReactions.contains(emoji);
                // received = surface; sent = surface high matches bubbles
                if (oneOfOurs) {
                    chip.setChipBackgroundColor(
                            MaterialColors.getColorStateListOrNull(
                                    context,
                                    com.google.android.material.R.attr
                                            .colorSurfaceContainerHighest));
                } else {
                    chip.setChipBackgroundColor(
                            MaterialColors.getColorStateListOrNull(
                                    context,
                                    com.google.android.material.R.attr.colorSurfaceContainerLow));
                }
                // Give the chip an explicit, state-independent outline so the
                // "border" never vanishes when the row enters its highlighted /
                // focused state (a stateful stroke color can resolve to nothing
                // for the focused state).
                chip.setChipStrokeColor(
                        android.content.res.ColorStateList.valueOf(
                                MaterialColors.getColor(
                                        chip, com.google.android.material.R.attr.colorOutline)));
                chip.setChipStrokeWidth(
                        context.getResources().getDisplayMetrics().density * 1.0f);
                chip.setOnClickListener(
                        v -> {
                            if (oneOfOurs) {
                                onModifiedReactions.accept(
                                        ImmutableSet.copyOf(
                                                Collections2.filter(
                                                        aggregated.ourReactions,
                                                        r -> !r.equals(emoji))));
                            } else {
                                onModifiedReactions.accept(
                                        new ImmutableSet.Builder<String>()
                                                .addAll(aggregated.ourReactions)
                                                .add(emoji)
                                                .build());
                            }
                        });
                chip.setOnLongClickListener(v -> { onDetailsClicked.apply(emoji); return true; });
                chipGroup.addView(chip);
            }
        }
    }
}
