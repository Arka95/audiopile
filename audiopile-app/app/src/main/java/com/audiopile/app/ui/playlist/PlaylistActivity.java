package com.audiopile.app.ui.playlist;

import android.content.Context;
import android.content.Intent;
import android.content.ClipData;
import android.content.ActivityNotFoundException;
import android.provider.DocumentsContract;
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
import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.storage.PlaylistActions;
import com.audiopile.app.importing.PlaylistType;
import com.audiopile.app.databinding.ActivityPlaylistBinding;
import com.audiopile.app.ui.common.UiState;
import com.audiopile.app.ui.common.ScreenInsets;
import com.audiopile.app.ui.common.PlaylistIcons;
import com.audiopile.app.ui.common.PlaylistActionsViewModel;
import com.audiopile.app.ui.home.MainActivity;
import com.audiopile.app.ui.songpicker.SongPickerActivity;
import com.google.android.material.snackbar.Snackbar;

import java.util.ArrayList;

public final class PlaylistActivity extends AppCompatActivity implements SongAdapter.Listener {
    private static final String EXTRA_PLAYLIST_URI = "playlist_uri";
    private static final String EXTRA_PLAYLIST_NAME = "playlist_name";
    private static final String EXTRA_REMOTE_URL = "remote_playlist_url";
    private static final String EXTRA_PLAYLIST_TYPE = "playlist_type";

    private ActivityPlaylistBinding binding;
    private PlaylistViewModel viewModel;
    private PlaylistActionsViewModel playlistActions;
    private SongAdapter adapter;
    private ItemTouchHelper itemTouchHelper;
    private String playlistUri;
    private String remotePlaylistUrl;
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

    public static Intent createRemoteIntent(Context context, CatalogPlaylist playlist) {
        return new Intent(context, PlaylistActivity.class)
                .putExtra(EXTRA_REMOTE_URL, playlist.url())
                .putExtra(EXTRA_PLAYLIST_NAME, playlist.name())
                .putExtra(EXTRA_PLAYLIST_TYPE, playlist.type().name());
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityPlaylistBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        ScreenInsets.apply(getWindow(), binding.getRoot());

        playlistUri = getIntent().getStringExtra(EXTRA_PLAYLIST_URI);
        remotePlaylistUrl = getIntent().getStringExtra(EXTRA_REMOTE_URL);
        String playlistName = getIntent().getStringExtra(EXTRA_PLAYLIST_NAME);
        if ((playlistUri == null && remotePlaylistUrl == null) || playlistName == null) {
            finish();
            return;
        }

        viewModel = new ViewModelProvider(this).get(PlaylistViewModel.class);
        playlistActions = new ViewModelProvider(this).get(PlaylistActionsViewModel.class);
        setupToolbar(playlistName);
        if (remotePlaylistUrl != null) {
            binding.addSongsButton.setVisibility(View.GONE);
            binding.playlistEditHint.setVisibility(View.GONE);
            binding.emptyDetail.setText(R.string.no_remote_songs_detail);
            binding.providerIcon.setVisibility(View.VISIBLE);
            binding.playlistPlaceholder.setVisibility(View.GONE);
            PlaylistType type = PlaylistType.UNKNOWN;
            try {
                type = PlaylistType.valueOf(getIntent().getStringExtra(EXTRA_PLAYLIST_TYPE));
            } catch (IllegalArgumentException | NullPointerException ignored) {}
            binding.providerIcon.setImageResource(PlaylistIcons.drawable(type));
            binding.providerIcon.setContentDescription(getString(PlaylistIcons.label(type)));
        }
        setupList();
        setupActions();
        observeState();
        observeFileActions();
        observePlaylistActions();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (viewModel != null) {
            if (remotePlaylistUrl != null) viewModel.loadRemote(remotePlaylistUrl);
            else if (playlistUri != null) viewModel.load(playlistUri);
        }
    }

    private void setupToolbar(String playlistName) {
        binding.toolbar.setTitle(playlistName);
        binding.toolbar.setNavigationIcon(R.drawable.ic_back);
        binding.toolbar.setNavigationOnClickListener(view -> getOnBackPressedDispatcher().onBackPressed());
        binding.playlistName.setText(playlistName);
    }

    private void setupList() {
        adapter = new SongAdapter(this, remotePlaylistUrl == null);
        binding.songList.setLayoutManager(new LinearLayoutManager(this));
        binding.songList.setAdapter(adapter);

        if (remotePlaylistUrl != null) return;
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
        binding.toolbar.inflateMenu(R.menu.playlist_actions);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_sync_playlist) {
                playlistActions.perform(PlaylistActions.Action.SYNC, actionTarget());
            } else if (item.getItemId() == R.id.action_delete_playlist) {
                confirmDelete();
            } else return false;
            return true;
        });
        binding.addSongsButton.setOnClickListener(
                view -> songPicker.launch(SongPickerActivity.createIntent(this)));
        binding.sharePlaylistButton.setVisibility(remotePlaylistUrl == null ? View.GONE : View.VISIBLE);
        binding.sharePlaylistButton.setOnClickListener(view -> shareRemotePlaylist());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                finish();
            }
        });
    }

    private PlaylistActions.Target actionTarget() {
        return new PlaylistActions.Target(remotePlaylistUrl == null ? playlistUri : remotePlaylistUrl,
                remotePlaylistUrl != null);
    }

    private void confirmDelete() {
        if (playlistActions.isBusy()) return;
        new AlertDialog.Builder(this).setTitle(R.string.delete_playlist)
                .setMessage(getString(remotePlaylistUrl == null ? R.string.delete_local_playlist_question
                        : R.string.delete_remote_playlist_question, binding.playlistName.getText()))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete, (dialog, which) ->
                        playlistActions.perform(PlaylistActions.Action.DELETE, actionTarget())).show();
    }

    private void observePlaylistActions() {
        playlistActions.getResults().observe(this, event -> {
            UiState<PlaylistActions.Outcome> state = event == null ? null : event.consume();
            if (state == null) return;
            if (state.getStatus() == UiState.Status.SUCCESS) {
                PlaylistActions.Outcome outcome = state.getData();
                if (outcome == PlaylistActions.Outcome.DELETED) {
                    finish();
                } else {
                    Snackbar.make(binding.getRoot(), PlaylistActionsViewModel.message(outcome), Snackbar.LENGTH_LONG)
                            .setAction(R.string.downloads_tab, view -> startActivity(
                                    new Intent(this, MainActivity.class).putExtra("show_downloads", true)
                                            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)))
                            .show();
                }
            } else if (state.getStatus() == UiState.Status.ERROR) {
                Snackbar.make(binding.getRoot(), state.getMessage(), Snackbar.LENGTH_LONG).show();
            }
        });
    }

    /** Share the remote playlist's original source URL through Android's text share sheet.
     * The catalog and local audio remain unchanged.
     */
    private void shareRemotePlaylist() {
        if (remotePlaylistUrl == null) return;
        Intent share = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, remotePlaylistUrl);
        try {
            startActivity(Intent.createChooser(share, getString(R.string.share_playlist)));
        } catch (ActivityNotFoundException | SecurityException exception) {
            Snackbar.make(binding.getRoot(), R.string.share_link_unavailable, Snackbar.LENGTH_LONG).show();
        }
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
                boolean empty = playlist.getEntries().isEmpty();
                binding.emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
                binding.songList.setVisibility(empty ? View.GONE : View.VISIBLE);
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
        if (remotePlaylistUrl != null || position == RecyclerView.NO_POSITION) {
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
        if (remotePlaylistUrl == null && adapter.isSongPosition(holder.getBindingAdapterPosition())) {
            itemTouchHelper.startDrag(holder);
        }
    }

    @Override public void onShareRequested(PlaylistEntry entry) {
        viewModel.requestFileAction(entry, PlaylistViewModel.FileAction.SHARE);
    }

    @Override public void onOpenFolderRequested(PlaylistEntry entry) {
        viewModel.requestFileAction(entry, PlaylistViewModel.FileAction.OPEN_FOLDER);
    }

    private void observeFileActions() {
        viewModel.getFileActions().observe(this, event -> {
            PlaylistViewModel.ResolvedFileAction action = event == null ? null : event.consume();
            if (action != null) launchFileAction(action);
        });
    }

    /** Open the system share sheet or a folder-capable file manager with temporary read access.
     * Unsupported handlers leave the current playlist untouched and show an actionable error.
     */
    private void launchFileAction(PlaylistViewModel.ResolvedFileAction action) {
        com.audiopile.app.data.storage.PlaylistRepository.AudioLocation location = action.location();
        Intent intent;
        if (action.action() == PlaylistViewModel.FileAction.SHARE) {
            intent = new Intent(Intent.ACTION_SEND).setType(location.mimeType())
                    .putExtra(Intent.EXTRA_STREAM, location.audioUri())
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.setClipData(ClipData.newRawUri("Audio", location.audioUri()));
            intent = Intent.createChooser(intent, getString(R.string.share_song));
        } else {
            intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(location.folderUri(), DocumentsContract.Document.MIME_TYPE_DIR)
                    .putExtra(DocumentsContract.EXTRA_INITIAL_URI, location.folderUri())
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException exception) {
            Snackbar.make(binding.getRoot(), R.string.file_action_unavailable, Snackbar.LENGTH_LONG).show();
        }
    }
}
