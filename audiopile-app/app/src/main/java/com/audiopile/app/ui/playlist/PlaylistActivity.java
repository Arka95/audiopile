package com.audiopile.app.ui.playlist;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistDocument;
import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.databinding.ActivityPlaylistBinding;
import com.audiopile.app.ui.common.Event;
import com.audiopile.app.ui.common.UiState;
import com.audiopile.app.ui.common.ScreenInsets;
import com.audiopile.app.ui.songpicker.SongPickerActivity;
import com.google.android.material.snackbar.Snackbar;

import java.util.ArrayList;
import java.util.List;

public final class PlaylistActivity extends AppCompatActivity implements SongAdapter.Listener {
    private static final String EXTRA_PLAYLIST_URI = "playlist_uri";
    private static final String EXTRA_PLAYLIST_NAME = "playlist_name";

    private ActivityPlaylistBinding binding;
    private PlaylistViewModel viewModel;
    private SongAdapter adapter;
    private ItemTouchHelper itemTouchHelper;
    private String playlistUri;
    private boolean dragChangedOrder;

    private final ActivityResultLauncher<Intent> songPicker = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() != RESULT_OK || result.getData() == null) {
                    return;
                }
                ArrayList<String> paths = result.getData().getStringArrayListExtra(
                        SongPickerActivity.EXTRA_SELECTED_PATHS);
                if (paths != null && !paths.isEmpty()) {
                    viewModel.addTracks(paths);
                }
            });

    public static Intent createIntent(Context context, String playlistUri, String playlistName) {
        return new Intent(context, PlaylistActivity.class)
                .putExtra(EXTRA_PLAYLIST_URI, playlistUri)
                .putExtra(EXTRA_PLAYLIST_NAME, playlistName);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityPlaylistBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        ScreenInsets.apply(getWindow(), binding.getRoot());

        playlistUri = getIntent().getStringExtra(EXTRA_PLAYLIST_URI);
        String playlistName = getIntent().getStringExtra(EXTRA_PLAYLIST_NAME);
        if (playlistUri == null || playlistName == null) {
            finish();
            return;
        }

        viewModel = new ViewModelProvider(this).get(PlaylistViewModel.class);
        setupToolbar(playlistName);
        setupList();
        setupActions();
        observeState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (viewModel != null && playlistUri != null) {
            viewModel.load(playlistUri);
        }
    }

    private void setupToolbar(String playlistName) {
        binding.toolbar.setTitle(playlistName);
        binding.toolbar.setNavigationIcon(R.drawable.ic_back);
        binding.toolbar.setNavigationOnClickListener(view -> getOnBackPressedDispatcher().onBackPressed());
        binding.playlistName.setText(playlistName);
    }

    private void setupList() {
        adapter = new SongAdapter(this);
        binding.songList.setLayoutManager(new LinearLayoutManager(this));
        binding.songList.setAdapter(adapter);

        ItemTouchHelper.Callback callback = new ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP | ItemTouchHelper.DOWN,
                0) {
            @Override
            public boolean onMove(
                    @androidx.annotation.NonNull RecyclerView recyclerView,
                    @androidx.annotation.NonNull RecyclerView.ViewHolder viewHolder,
                    @androidx.annotation.NonNull RecyclerView.ViewHolder target) {
                boolean moved = adapter.move(
                        viewHolder.getBindingAdapterPosition(),
                        target.getBindingAdapterPosition());
                dragChangedOrder = dragChangedOrder || moved;
                return moved;
            }

            @Override
            public void onSwiped(
                    @androidx.annotation.NonNull RecyclerView.ViewHolder viewHolder,
                    int direction) {
                // Swipe actions are intentionally disabled.
            }

            @Override
            public boolean isLongPressDragEnabled() {
                return false;
            }

            @Override
            public void clearView(
                    @androidx.annotation.NonNull RecyclerView recyclerView,
                    @androidx.annotation.NonNull RecyclerView.ViewHolder viewHolder) {
                super.clearView(recyclerView, viewHolder);
                if (dragChangedOrder) {
                    dragChangedOrder = false;
                    viewModel.reorderTracks(adapter.snapshot());
                }
            }
        };
        itemTouchHelper = new ItemTouchHelper(callback);
        itemTouchHelper.attachToRecyclerView(binding.songList);
    }

    private void setupActions() {
        binding.addSongsButton.setOnClickListener(
                view -> songPicker.launch(SongPickerActivity.createIntent(this)));
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                finish();
            }
        });
    }

    private void observeState() {
        viewModel.getPlaylist().observe(this, state -> {
            binding.progress.setVisibility(
                    state.getStatus() == UiState.Status.LOADING ? View.VISIBLE : View.GONE);
            binding.addSongsButton.setEnabled(state.getStatus() != UiState.Status.LOADING);
            PlaylistDocument playlist = state.getData();
            if (playlist != null && state.getStatus() != UiState.Status.LOADING) {
                adapter.submitEntries(playlist.getEntries());
                binding.playlistName.setText(playlist.getName());
                binding.toolbar.setTitle(playlist.getName());
                binding.songCount.setText(getResources().getQuantityString(
                        R.plurals.songs,
                        playlist.getEntries().size(),
                        playlist.getEntries().size()));
                binding.emptyState.setVisibility(View.GONE);
            }
            if (state.getStatus() == UiState.Status.ERROR && state.getMessage() != null) {
                Snackbar.make(binding.getRoot(), state.getMessage(), Snackbar.LENGTH_LONG).show();
            }
        });
        viewModel.getMessages().observe(this, event -> {
            if (event == null) {
                return;
            }
            String message = event.consume();
            if (message != null) {
                Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    public void onRemoveRequested(int position, PlaylistEntry entry) {
        if (position == RecyclerView.NO_POSITION) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.remove_song)
                .setMessage(getString(R.string.remove_song_question, entry.getTitle()))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.remove, (dialog, which) ->
                        viewModel.removeTrack(position, entry.getPath()))
                .show();
    }

    @Override
    public void onDragRequested(RecyclerView.ViewHolder holder) {
        if (adapter.isSongPosition(holder.getBindingAdapterPosition())) {
            itemTouchHelper.startDrag(holder);
        }
    }
}
