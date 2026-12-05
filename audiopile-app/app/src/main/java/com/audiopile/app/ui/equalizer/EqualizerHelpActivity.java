package com.audiopile.app.ui.equalizer;

import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ActivityEqualizerHelpBinding;
import com.audiopile.app.ui.common.ScreenInsets;
import com.audiopile.app.ui.common.TapFeedback;

/** Read-only guide to equalizer controls, using the player theme and overlay navigation. */
public final class EqualizerHelpActivity extends AppCompatActivity {
    /** Display the scrollable guide without accessing or changing equalizer settings.
     * The overlay Back button returns to the existing equalizer screen with click feedback.
     */
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        var binding = ActivityEqualizerHelpBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        ScreenInsets.apply(getWindow(), binding.getRoot());
        setTitle(R.string.eq_help_title);
        binding.backButton.setOnClickListener(clicked -> {
            TapFeedback.click(clicked);
            getOnBackPressedDispatcher().onBackPressed();
        });
    }
}
