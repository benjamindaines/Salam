package eu.siacs.conversations.ui;

import static eu.siacs.conversations.ui.XmppActivity.configureActionBar;

import android.os.Bundle;
import android.text.SpannableString;
import android.text.method.LinkMovementMethod;
import androidx.databinding.DataBindingUtil;
import de.gultsch.common.Linkify;
import eu.siacs.conversations.R;
import eu.siacs.conversations.databinding.ActivityAboutBinding;
import eu.siacs.conversations.ui.text.FixedURLSpan;

public class AboutActivity extends ActionBarActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        final ActivityAboutBinding binding =
                DataBindingUtil.setContentView(this, R.layout.activity_about);
        final var text = new SpannableString(getString(R.string.pref_about_message));
        Linkify.addLinks(text);
        FixedURLSpan.fix(text);
        binding.about.setText(text);
        binding.about.setMovementMethod(LinkMovementMethod.getInstance());
        // Replace the harsh default link/selection highlight with a subtle
        // translucent tint of the theme accent.
        final int accent =
                com.google.android.material.color.MaterialColors.getColor(
                        binding.about,
                        androidx.appcompat.R.attr.colorPrimary);
        binding.about.setHighlightColor(
                androidx.core.graphics.ColorUtils.setAlphaComponent(accent, 0x33));
        // The link-bearing text would otherwise light up entirely under the
        // keyboard's default focus highlight.
        Activities.disableFocusHighlight(binding.getRoot());
        Activities.setStatusAndNavigationBarColors(this, binding.getRoot());

        setSupportActionBar(binding.toolbar);
        configureActionBar(getSupportActionBar());
        setTitle(getString(R.string.title_activity_about_x, getString(R.string.app_name_display)));
    }
}
