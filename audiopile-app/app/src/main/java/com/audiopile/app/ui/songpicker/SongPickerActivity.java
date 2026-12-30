package com.audiopile.app.ui.songpicker;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;

import com.audiopile.app.R;
import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.databinding.ActivitySongPickerBinding;
import com.audiopile.app.ui.common.UiState;
import com.audiopile.app.ui.common.LibraryTracksContent;
import com.audiopile.app.ui.common.LibraryTracksViewModel;
import com.audiopile.app.ui.common.NavigationActivity;
import com.audiopile.app.ui.common.AudioFileActions;

import java.util.List;

public final class SongPickerActivity extends NavigationActivity {
    public static final String EXTRA_SELECTED_PATHS = "selected_paths";

    private ActivitySongPickerBinding binding;
    private LibraryTracksViewModel viewModel;

    public static Intent createIntent(Context context) {
        return new Intent(context, SongPickerActivity.class);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivitySongPickerBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        setupBackNavigation();
        binding.addButton.setOnClickListener(view -> finishWithSelection());

        viewModel = new ViewModelProvider(this).get(LibraryTracksViewModel.class);
        LibraryTracksContent.bind(binding.libraryTracks, this, viewModel, true, viewModel::toggleSelection);
        AudioFileActions.bind(this, binding.getRoot(), viewModel, viewModel::load);
        viewModel.getSelectedPaths().observe(this, paths -> renderSelectionCount(paths.size()));
        UiState<List<LibraryTrack>> currentState = viewModel.getTracks().getValue();
        if (currentState == null || currentState.getStatus() == UiState.Status.IDLE) {
            viewModel.load();
        }
    }

    private void setupBackNavigation() {
        setTitle(R.string.select_tracks);
        var search = binding.libraryTracks.searchBox;
        var margins = (android.view.ViewGroup.MarginLayoutParams) search.getLayoutParams();
        margins.setMarginStart(Math.round(64 * getResources().getDisplayMetrics().density));
        search.setLayoutParams(margins);
        binding.backButton.setOnClickListener(clicked -> {
            com.audiopile.app.ui.common.TapFeedback.click(clicked);
            getOnBackPressedDispatcher().onBackPressed();
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                setResult(RESULT_CANCELED);
                finish();
            }
        });
    }

    private void renderSelectionCount(int count) {
        binding.selectionCount.setText(getString(R.string.selected_count, count));
        binding.addButton.setEnabled(count > 0);
    }

    private void finishWithSelection() {
        Intent result = new Intent().putStringArrayListExtra(
                EXTRA_SELECTED_PATHS,
                viewModel.selectedPaths());
        setResult(RESULT_OK, result);
        finish();
    }
}
