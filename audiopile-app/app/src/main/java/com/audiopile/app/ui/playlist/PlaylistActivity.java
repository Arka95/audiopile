package com.audiopile.app.ui.playlist;

import android.content.Context;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.os.Bundle;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.Player;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.data.model.PlaylistDocument;
import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.storage.PlaylistActions;
import com.audiopile.app.importing.PlaylistType;
import com.audiopile.app.databinding.ActivityPlaylistBinding;
import com.audiopile.app.ui.common.UiState;
import com.audiopile.app.ui.common.PlaylistArtwork;
import com.audiopile.app.ui.common.PlaylistActionsViewModel;
import com.audiopile.app.ui.common.PlaylistRefreshControl;
import com.audiopile.app.ui.common.PlayingSongRows;
import com.audiopile.app.ui.common.TapFeedback;
import com.audiopile.app.ui.common.InteractionMotion;
import com.audiopile.app.ui.common.NavigationActivity;
import com.audiopile.app.ui.common.LibrarySongsViewModel;
import com.audiopile.app.ui.common.SongFileActions;
import com.audiopile.app.ui.common.LocalSongMenu;
import com.audiopile.app.ui.common.AddToPlaylistViewModel;
import com.audiopile.app.ui.common.AddToPlaylistSheet;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.playback.PlaybackQueue;
import com.audiopile.app.recommendations.OnlineSong;
import com.audiopile.app.playback.PlaybackConnection;
import com.audiopile.app.playback.PlaybackObserver;
import com.audiopile.app.ui.home.MainActivity;
import com.audiopile.app.ui.songpicker.SongPickerActivity;
import com.google.android.material.snackbar.Snackbar;
import com.audiopile.app.ui.common.UiPrompts;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class PlaylistActivity extends NavigationActivity implements SongAdapter.Listener {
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
    private LibrarySongsViewModel localFiles;
    private PlaylistRecommendationsViewModel recommendations;
    private com.google.android.material.bottomsheet.BottomSheetDialog recommendationDestinationSheet;
    private AddToPlaylistViewModel addToPlaylist;
    private AddToPlaylistSheet playlistSheet;
    private PlaylistRefreshControl playlistRefresh;
    private boolean headerExpanded = true;
    private Player playingPlayer;
    private String playingPath;
    private String playingMediaId;
    private int playingOccurrence;
    private boolean focusPlayingPending = true;
    private boolean draggingSong;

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
        setLandscapeContent(true, binding.playlistAppBar);

        playlistUri = savedInstanceState == null ? getIntent().getStringExtra(EXTRA_PLAYLIST_URI)
                : savedInstanceState.getString(EXTRA_PLAYLIST_URI);
        remotePlaylistUrl = getIntent().getStringExtra(EXTRA_REMOTE_URL);
        String playlistName = getIntent().getStringExtra(EXTRA_PLAYLIST_NAME);
        if ((playlistUri == null && remotePlaylistUrl == null) || playlistName == null) {
            finish();
            return;
        }

        viewModel = new ViewModelProvider(this).get(PlaylistViewModel.class);
        playlistActions = new ViewModelProvider(this).get(PlaylistActionsViewModel.class);
        setupHeader(playlistName);
        if (remotePlaylistUrl != null) {
            binding.syncPlaylistButton.setVisibility(View.VISIBLE);
            binding.playPlaylistButton.setVisibility(View.GONE);
            binding.playlistActionButton.setImageResource(R.drawable.ic_share);
            binding.playlistActionButton.setContentDescription(getString(R.string.share_playlist));
            binding.emptyDetail.setText(R.string.no_remote_songs_detail);
            binding.providerIcon.setVisibility(View.VISIBLE);
            PlaylistType type = PlaylistType.UNKNOWN;
            try {
                type = PlaylistType.valueOf(getIntent().getStringExtra(EXTRA_PLAYLIST_TYPE));
            } catch (IllegalArgumentException | NullPointerException ignored) {}
            PlaylistArtwork.bindRemote(binding.providerIcon, type);
        } else {
            PlaylistArtwork.bindLocal(binding.providerIcon, playlistName);
            binding.providerIcon.setContentDescription(getString(R.string.change_playlist_artwork));
            binding.providerIcon.setOnClickListener(view ->
                    PlaylistArtwork.choose(binding.providerIcon, binding.playlistName.getText().toString()));
        }
        setupList();
        binding.playlistAppBar.addOnOffsetChangedListener(
                (com.google.android.material.appbar.AppBarLayout.OnOffsetChangedListener)
                        (bar, offset) -> headerExpanded = offset == 0);
        binding.playlistRefresh.setOnChildScrollUpCallback(
                (parent, child) -> draggingSong || !headerExpanded || binding.songList.canScrollVertically(-1));
        playlistRefresh = new PlaylistRefreshControl(this, binding.playlistRefresh,
                () -> remotePlaylistUrl != null, () -> {
                    if (remotePlaylistUrl != null) viewModel.loadRemote(remotePlaylistUrl);
                    else viewModel.load(playlistUri);
                });
        if (remotePlaylistUrl == null) {
            recommendations = new ViewModelProvider(this).get(PlaylistRecommendationsViewModel.class);
            recommendations.getState().observe(this, state -> {
                adapter.submitRecommendations(state);
                if (state.getStatus() == UiState.Status.IDLE && recommendationDestinationSheet != null) {
                    recommendationDestinationSheet.dismiss();
                }
                var batch = state.getData();
                if (batch != null) {
                    binding.songList.post(() -> recommendations.onRowsRendered(batch.songs()));
                }
            });
            recommendations.getMessages().observe(this, event -> {
                Integer message = event == null ? null : event.consume();
                if (message != null) Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_LONG).show();
            });
            recommendations.getDestinationChoices().observe(this, event -> {
                var selection = event == null ? null : event.consume();
                if (selection == null) return;
                if (recommendationDestinationSheet != null) recommendationDestinationSheet.dismiss();
                recommendationDestinationSheet = AddToPlaylistSheet.chooseDestination(this,
                        selection.root(), selection.playlists(),
                        destination -> recommendations.addToDestination(selection, destination.getDocumentUri()));
            });
            recommendations.getAddResults().observe(this, event -> {
                var result = event == null ? null : event.consume();
                if (result == null) return;
                String message = result.added()
                        ? getString(R.string.recommendation_added_to_playlist, result.title(), result.destination())
                        : getString(R.string.recommendation_failed, result.title());
                Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_SHORT).show();
                if (result.added() && result.currentPlaylist() && playlistUri != null) viewModel.load(playlistUri);
            });
            localFiles = new ViewModelProvider(this).get(LibrarySongsViewModel.class);
            addToPlaylist = new ViewModelProvider(this).get(AddToPlaylistViewModel.class);
            playlistSheet = AddToPlaylistSheet.bind(this, binding.getRoot(), addToPlaylist, ignored -> {}, added -> {
                if (playlistUri != null && (playlistUri.equals(added.previousDocumentUri())
                        || playlistUri.equals(added.playlist().getDocumentUri()))) {
                    playlistUri = added.playlist().getDocumentUri();
                    viewModel.load(playlistUri);
                }
            });
            SongFileActions.bind(this, binding.getRoot(), localFiles, () -> viewModel.load(playlistUri));
            ((com.audiopile.app.AudiopileApplication) getApplication()).getSongArtwork().observe(this, adapter);
            new PlaybackObserver(this, ((AudiopileApplication) getApplication()).getPlayback(), player -> {
                playingPlayer = player;
                if (player != null && player.isPlaying() && recommendations != null) recommendations.stopPreview();
                updatePlayingSong();
            });
        }
        setupActions();
        observeState();
        observePlaylistActions();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (recommendations != null) recommendations.setScreenActive(true);
        if (viewModel != null) {
            if (remotePlaylistUrl != null) viewModel.loadRemote(remotePlaylistUrl);
            else if (playlistUri != null) viewModel.load(playlistUri);
        }
    }

    private void setupHeader(String playlistName) {
        binding.backButton.setOnClickListener(view -> {
            TapFeedback.click(view);
            getOnBackPressedDispatcher().onBackPressed();
        });
        binding.playlistName.setText(playlistName);
    }

    private void setupList() {
        adapter = new SongAdapter(this, remotePlaylistUrl == null);
        binding.songList.setLayoutManager(new LinearLayoutManager(this));
        binding.songList.setAdapter(adapter);

        if (remotePlaylistUrl != null) return;
        var swipeRemoval = new com.audiopile.app.ui.common.SwipeRemovalDecoration(this);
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
                if (moved) TapFeedback.tick(viewHolder.itemView);
                return moved;
            }

            @Override
            public void onSwiped(
                    @androidx.annotation.NonNull RecyclerView.ViewHolder viewHolder,
                    int direction) {
                TapFeedback.heavy(viewHolder.itemView);
                adapter.dismissRecommendation(viewHolder.getBindingAdapterPosition());
            }

            @Override
            public boolean isLongPressDragEnabled() {
                return true;
            }

            @Override
            public int getMovementFlags(@androidx.annotation.NonNull RecyclerView recyclerView,
                                        @androidx.annotation.NonNull RecyclerView.ViewHolder holder) {
                int position = holder.getBindingAdapterPosition();
                if (adapter.isSongPosition(position)) return super.getMovementFlags(recyclerView, holder);
                return adapter.isRecommendationPosition(position)
                        ? makeMovementFlags(0, ItemTouchHelper.LEFT) : 0;
            }

            @Override
            public void onChildDraw(@androidx.annotation.NonNull android.graphics.Canvas canvas,
                    @androidx.annotation.NonNull RecyclerView recyclerView,
                    @androidx.annotation.NonNull RecyclerView.ViewHolder holder,
                    float dx, float dy, int state, boolean active) {
                if (state == ItemTouchHelper.ACTION_STATE_SWIPE) {
                    swipeRemoval.draw(canvas, recyclerView, holder, dx);
                }
                super.onChildDraw(canvas, recyclerView, holder, dx, dy, state, active);
            }

            @Override
            public void onSelectedChanged(@Nullable RecyclerView.ViewHolder holder, int actionState) {
                super.onSelectedChanged(holder, actionState);
                if (holder != null && actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    draggingSong = true;
                    // Calling this on RecyclerView itself cancels ItemTouchHelper's drag.
                    binding.songList.getParent().requestDisallowInterceptTouchEvent(true);
                    TapFeedback.heavy(holder.itemView);
                    InteractionMotion.drag(holder.itemView, true);
                }
            }

            @Override
            public void clearView(
                    @androidx.annotation.NonNull RecyclerView recyclerView,
                    @androidx.annotation.NonNull RecyclerView.ViewHolder viewHolder) {
                super.clearView(recyclerView, viewHolder);
                draggingSong = false;
                binding.songList.getParent().requestDisallowInterceptTouchEvent(false);
                InteractionMotion.drag(viewHolder.itemView, false);
                if (dragChangedOrder) {
                    dragChangedOrder = false;
                    TapFeedback.tick(viewHolder.itemView);
                    viewModel.reorderTracks(adapter.snapshot());
                }
                binding.songList.post(PlaylistActivity.this::updatePlayingSong);
            }
        };
        itemTouchHelper = new ItemTouchHelper(callback);
        itemTouchHelper.attachToRecyclerView(binding.songList);
    }

    private void setupActions() {
        binding.playlistOptionsButton.setOnClickListener(view -> {
            TapFeedback.click(view);
            var menu = UiPrompts.popup(this, view);
            menu.inflate(R.menu.playlist_delete_actions);
            menu.getMenu().findItem(R.id.action_rename_playlist).setVisible(remotePlaylistUrl == null);
            menu.setOnMenuItemClickListener(item -> {
                TapFeedback.click(view);
                if (item.getItemId() == R.id.action_delete_playlist) confirmDelete();
                else if (item.getItemId() == R.id.action_rename_playlist) promptRename();
                else return false;
                return true;
            });
            menu.show();
        });
        binding.syncPlaylistButton.setOnClickListener(view -> {
            TapFeedback.click(view);
            var target = actionTarget();
            UiPrompts.confirm(this, R.string.sync_playlist,
                    getString(R.string.sync_playlist_question, binding.playlistName.getText()),
                    R.string.sync, () -> playlistActions.perform(PlaylistActions.Action.SYNC, target));
        });
        binding.playPlaylistButton.setOnClickListener(view -> {
            TapFeedback.click(view);
            playPlaylist(adapter.snapshot(), 0);
        });
        binding.playlistActionButton.setOnClickListener(view -> {
            TapFeedback.click(view);
            if (remotePlaylistUrl != null) shareRemotePlaylist();
            else songPicker.launch(SongPickerActivity.createIntent(this));
        });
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

    private void promptRename() {
        if (remotePlaylistUrl != null || playlistActions.isBusy()) return;
        String originalName = binding.playlistName.getText().toString();
        AddToPlaylistSheet.promptName(this, R.string.rename_playlist, R.string.rename, originalName,
                name -> playlistActions.rename(actionTarget(), originalName, name));
    }

    private void confirmDelete() {
        if (playlistActions.isBusy()) return;
        UiPrompts.dialog(this).setTitle(R.string.delete_playlist)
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
            binding.syncPlaylistButton.setEnabled(!playlistActions.isBusy());
            if (state.getStatus() == UiState.Status.SUCCESS) {
                PlaylistActions.Outcome outcome = state.getData();
                if (outcome == PlaylistActions.Outcome.DELETED) {
                    finish();
                } else if (outcome == PlaylistActions.Outcome.RENAMED) {
                    PlaylistDocument renamed = playlistActions.getRenamedPlaylist();
                    playlistUri = renamed.getDocumentUri();
                    getIntent().putExtra(EXTRA_PLAYLIST_URI, playlistUri)
                            .putExtra(EXTRA_PLAYLIST_NAME, renamed.getName());
                    viewModel.load(playlistUri);
                    Snackbar.make(binding.getRoot(), R.string.playlist_renamed, Snackbar.LENGTH_SHORT).show();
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
            adapter.setPlaylistBusy(state.getStatus() != UiState.Status.SUCCESS);
            binding.progress.setVisibility(
                    state.getStatus() == UiState.Status.LOADING ? View.VISIBLE : View.GONE);
            binding.playlistActionButton.setEnabled(
                    remotePlaylistUrl != null || state.getStatus() != UiState.Status.LOADING);
            PlaylistDocument playlist = state.getData();
            binding.playPlaylistButton.setEnabled(remotePlaylistUrl == null
                    && state.getStatus() == UiState.Status.SUCCESS
                    && playlist != null && !playlist.getEntries().isEmpty());
            if (playlist != null && state.getStatus() != UiState.Status.LOADING) {
                if (remotePlaylistUrl == null && state.getStatus() == UiState.Status.SUCCESS) {
                    playlistUri = playlist.getDocumentUri();
                    getIntent().putExtra(EXTRA_PLAYLIST_URI, playlistUri);
                }
                adapter.submitEntries(playlist.getEntries());
                if (recommendations != null && state.getStatus() == UiState.Status.SUCCESS) {
                    recommendations.load(playlist);
                }
                if (remotePlaylistUrl == null) updatePlayingSong();
                binding.playlistName.setText(playlist.getName());
                if (remotePlaylistUrl == null) PlaylistArtwork.bindLocal(binding.providerIcon, playlist.getName());
                binding.songCount.setText(getResources().getQuantityString(
                        R.plurals.songs,
                        playlist.getEntries().size(),
                        playlist.getEntries().size()));
                boolean empty = playlist.getEntries().isEmpty();
                binding.emptyState.setVisibility(empty && remotePlaylistUrl != null ? View.VISIBLE : View.GONE);
                binding.songList.setVisibility(empty && remotePlaylistUrl != null ? View.GONE : View.VISIBLE);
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

    @Override protected void onSaveInstanceState(@androidx.annotation.NonNull Bundle state) {
        super.onSaveInstanceState(state);
        state.putString(EXTRA_PLAYLIST_URI, playlistUri);
    }

    @Override
    public void onRemoveRequested(int position, PlaylistEntry entry) {
        if (remotePlaylistUrl != null || position == RecyclerView.NO_POSITION) {
            return;
        }
        UiPrompts.dialog(this)
                .setTitle(R.string.remove_song)
                .setMessage(getString(R.string.remove_song_question, entry.getTitle()))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.remove, (dialog, which) ->
                        viewModel.removeTrack(position, entry.getPath()))
                .show();
    }

    @Override public void onShareRequested(PlaylistEntry entry) {
        localFiles.performFileAction(entry.getPath(), LocalSongMenu.Action.SHARE);
    }

    @Override public void onQueueRequested(PlaylistEntry entry) {
        boolean queued = ((AudiopileApplication) getApplication()).getPlayback().addToQueue(
                new PlaybackQueue.Track(entry.getPath(), entry.getTitle(), entry.getArtist()));
        if (queued) Snackbar.make(binding.getRoot(), R.string.song_added_to_queue, Snackbar.LENGTH_SHORT).show();
    }

    @Override public void onAddToPlaylistRequested(PlaylistEntry entry) {
        var root = new LibraryPreferences(this).getLibraryRoot();
        if (root == null) {
            Snackbar.make(binding.getRoot(), R.string.playback_library_changed, Snackbar.LENGTH_LONG).show();
            return;
        }
        addToPlaylist.choose(root.toString(), entry.getPath());
    }

    @Override public void onPlayRequested(int position, PlaylistEntry entry) {
        if (remotePlaylistUrl != null) return;
        var entries = adapter.snapshot();
        if (!adapter.isSongPosition(position) || entries.get(position) != entry) return;
        playPlaylist(entries, position);
    }

    /** Replace the playback queue with the current playlist order and start at the selected track.
     * An empty playlist leaves the current queue unchanged.
     */
    private void playPlaylist(List<PlaylistEntry> entries, int position) {
        if (entries.isEmpty()) return;
        focusPlayingPending = true;
        ((AudiopileApplication) getApplication()).getPlayback().play(PlaybackQueue.playlist(entries, position));
    }

    /** Follow shared playback with library ownership and duplicate-occurrence aware highlighting.
     * Drag gestures defer player-driven rebinds; a new song is brought into view once.
     */
    private void updatePlayingSong() {
        if (draggingSong) return;
        String path = PlayingSongRows.libraryPath(this, playingPlayer);
        var item = playingPlayer == null ? null : playingPlayer.getCurrentMediaItem();
        String mediaId = item == null ? null : item.mediaId;
        if (!Objects.equals(path, playingPath) || !Objects.equals(mediaId, playingMediaId)) {
            playingPath = path;
            playingMediaId = mediaId;
            playingOccurrence = 0;
            focusPlayingPending = true;
            if (path != null) {
                for (int index = 0; index < playingPlayer.getCurrentMediaItemIndex(); index++) {
                    var queued = playingPlayer.getMediaItemAt(index);
                    if (path.equals(PlaybackConnection.path(queued))
                            && PlaybackConnection.root(item).equals(PlaybackConnection.root(queued))) {
                        playingOccurrence++;
                    }
                }
            }
        }
        int position = adapter.setPlayingSong(path, mediaId, playingOccurrence);
        if (position >= 0 && focusPlayingPending) {
            focusPlayingPending = false;
            binding.songList.post(this::focusPlayingSong);
        }
    }

    private void focusPlayingSong() {
        if (!draggingSong && adapter != null) PlayingSongRows.focus(binding.songList, adapter.playingPosition());
    }

    @Override protected void onMiniPlayerPlayPause() {
        if (remotePlaylistUrl == null) focusPlayingSong();
    }

    @Override public void onDeleteRequested(PlaylistEntry entry) {
        if (remotePlaylistUrl == null) SongFileActions.request(this, localFiles,
                LocalSongMenu.Action.DELETE, entry.getPath(), entry.getTitle());
    }

    @Override public void onOpenFolderRequested(PlaylistEntry entry) {
        localFiles.performFileAction(entry.getPath(), LocalSongMenu.Action.OPEN_FOLDER);
    }

    @Override public void onRefreshRecommendations() {
        if (recommendations != null) recommendations.refresh();
    }

    @Override public void onAddRecommendation(OnlineSong song) {
        if (recommendations != null) recommendations.add(song);
    }

    @Override public void onPreviewRecommendation(OnlineSong song) {
        if (recommendations != null) recommendations.togglePreview(song);
    }

    @Override public void onChooseRecommendationDestination(OnlineSong song) {
        if (recommendations != null) recommendations.chooseDestination(song);
    }

    @Override public void onDismissRecommendation(OnlineSong song) {
        if (recommendations != null) recommendations.dismiss(song);
    }

    @Override protected void onPause() {
        super.onPause();
        if (recommendationDestinationSheet != null) recommendationDestinationSheet.dismiss();
        if (recommendations != null) {
            recommendations.setScreenActive(false);
            recommendations.cancelDestinationChoice();
            recommendations.stopPreview();
        }
    }
}
