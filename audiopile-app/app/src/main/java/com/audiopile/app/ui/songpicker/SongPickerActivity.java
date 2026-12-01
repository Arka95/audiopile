package com.audiopile.app.ui.songpicker;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.audiopile.app.R;
import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.databinding.ActivitySongPickerBinding;
import com.audiopile.app.ui.common.UiState;
import com.audiopile.app.ui.common.ScreenInsets;
import com.google.android.material.snackbar.Snackbar;

import java.util.List;

public final class SongPickerActivity extends AppCompatActivity {
    public static final String EXTRA_SELECTED_PATHS = "selected_paths";

    private ActivitySongPickerBinding binding;
    private LibraryTrackAdapter adapter;

    public static Intent createIntent(Context context) {
        return new Intent(context, SongPickerActivity.class);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivitySongPickerBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        ScreenInsets.apply(getWindow(), binding.getRoot());

        setupToolbar();
        adapter = new LibraryTrackAdapter(this::renderSelectionCount);
        binding.songList.setLayoutManager(new LinearLayoutManager(this));
        binding.songList.setAdapter(adapter);
        binding.addButton.setOnClickListener(view -> finishWithSelection());

        SongPickerViewModel viewModel = new ViewModelProvider(this).get(SongPickerViewModel.class);
        viewModel.getTracks().observe(this, this::renderState);
        UiState<List<LibraryTrack>> currentState = viewModel.getTracks().getValue();
        if (currentState == null || currentState.getStatus() == UiState.Status.IDLE) {
            viewModel.load();
        }
    }

    private void setupToolbar() {
        binding.toolbar.setNavigationIcon(R.drawable.ic_back);
        binding.toolbar.setNavigationOnClickListener(view -> getOnBackPressedDispatcher().onBackPressed());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                setResult(RESULT_CANCELED);
                finish();
            }
        });
    }

    private void renderState(UiState<List<LibraryTrack>> state) {
        binding.progress.setVisibility(
                state.getStatus() == UiState.Status.LOADING ? View.VISIBLE : View.GONE);
        List<LibraryTrack> tracks = state.getData();
        if (tracks != null) {
            adapter.submitTracks(tracks);
            binding.emptyState.setVisibility(tracks.isEmpty() ? View.VISIBLE : View.GONE);
            binding.songList.setVisibility(tracks.isEmpty() ? View.GONE : View.VISIBLE);
        }
        if (state.getStatus() == UiState.Status.ERROR && state.getMessage() != null) {
            binding.emptyState.setVisibility(View.VISIBLE);
            binding.emptyState.setText(state.getMessage());
            Snackbar.make(binding.getRoot(), state.getMessage(), Snackbar.LENGTH_LONG).show();
        }
    }

    private void renderSelectionCount(int count) {
        binding.selectionCount.setText(getString(R.string.selected_count, count));
        binding.addButton.setEnabled(count > 0);
    }

    private void finishWithSelection() {
        Intent result = new Intent().putStringArrayListExtra(
                EXTRA_SELECTED_PATHS,
                adapter.getSelectedPaths());
        setResult(RESULT_OK, result);
        finish();
    }
}
