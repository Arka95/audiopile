package com.audiopile.app.ui.home;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.InputMethodManager;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.widget.PopupMenu;
import androidx.lifecycle.ViewModelProvider;
import androidx.lifecycle.Lifecycle;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.PlaylistActions;
import com.audiopile.app.databinding.ActivityMainBinding;
import com.audiopile.app.databinding.ActivityLibraryFoldersBinding;
import com.audiopile.core.model.LinkType;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.SharedLink;
import com.audiopile.app.jobs.ImportJobs;
import com.audiopile.app.ui.common.AddDownloadDialog;
import com.audiopile.app.ui.common.PlaylistActionsViewModel;
import com.audiopile.app.ui.common.PlaylistRefreshControl;
import com.audiopile.app.ui.common.UiState;
import com.audiopile.app.ui.common.LibraryTracksContent;
import com.audiopile.app.ui.common.AddToPlaylistSheet;
import com.audiopile.app.ui.common.AddToPlaylistViewModel;
import com.audiopile.app.ui.common.LibraryTracksViewModel;
import com.audiopile.app.ui.common.NavigationActivity;
import com.audiopile.app.ui.common.AudioFileActions;
import com.audiopile.app.ui.folders.LibraryFoldersContent;
import com.audiopile.app.ui.playlist.PlaylistActivity;
import com.audiopile.app.ui.settings.SettingsActivity;
import com.google.android.material.snackbar.Snackbar;
import com.audiopile.app.ui.common.UiPrompts;

import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends NavigationActivity {
    private static final String STATE_PENDING_DOWNLOADS = "pending_downloads";
    private static final String STATE_PICKING_DIRECTORY = "picking_directory";

    private ActivityMainBinding binding;
    private MainViewModel viewModel;
    private LibraryTracksViewModel libraryTracks;
    private PlaylistActionsViewModel playlistActions;
    private AddToPlaylistViewModel addToPlaylist;
    private AddToPlaylistSheet playlistSheet;
    private PlaylistAdapter adapter;
    private PlaylistRefreshControl playlistRefresh;
    private DownloadJobAdapter downloadJobs;
    private List<WorkInfo> downloadWork = List.of();
    private boolean jobsLoaded;
    private boolean unfinishedJobs;
    private int selectedDestination = R.id.nav_home;
    private boolean destinationShown;
    private LibraryFoldersContent folders;
    private final ArrayList<String> pendingDownloadUrls = new ArrayList<>();
    private boolean pickingDirectory;
    private final ActivityResultLauncher<String> notificationPermission = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> {});

    private final ActivityResultLauncher<Uri> directoryPicker = registerForActivityResult(
            new ActivityResultContracts.OpenDocumentTree(),
            this::onDirectorySelected);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        viewModel = new ViewModelProvider(this).get(MainViewModel.class);
        libraryTracks = new ViewModelProvider(this).get(LibraryTracksViewModel.class);
        playlistActions = new ViewModelProvider(this).get(PlaylistActionsViewModel.class);
        setupToolbarActions();
        setupPlaylistList();
        playlistRefresh = new PlaylistRefreshControl(this, binding.playlistsContent,
                viewModel::isShowingRemotePlaylists, () -> {
                    viewModel.refresh();
                    if (selectedDestination == R.id.nav_all_tracks) libraryTracks.load();
                });
        setupLibraryTracks();
        setupActions();
        observePlaylists();
        setupBackNavigation();
        renderPlaylistHeader();
        setupDownloads();
        observeRemoteSync();
        observePlaylistActions();
        int initialDestination = getIntent().getBooleanExtra("show_downloads", false)
                ? R.id.nav_downloads : R.id.nav_home;
        initialDestination = getIntent().getIntExtra(EXTRA_DESTINATION, initialDestination);
        if (savedInstanceState != null) {
            initialDestination = savedInstanceState.getInt("destination",
                    savedInstanceState.getBoolean("show_downloads", false)
                            ? R.id.nav_downloads : initialDestination);
            var pending = savedInstanceState.getStringArrayList(STATE_PENDING_DOWNLOADS);
            if (pending != null) pendingDownloadUrls.addAll(pending);
            pickingDirectory = savedInstanceState.getBoolean(STATE_PICKING_DIRECTORY);
        }
        showDestination(initialDestination);
        if (savedInstanceState == null) acceptShare(getIntent());
        else if (!pickingDirectory && !pendingDownloadUrls.isEmpty() && !viewModel.isConfigured()) {
            showDirectoryPrompt(R.string.library_not_configured);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        selectNavigationDestination(selectedDestination);
        if (viewModel != null && viewModel.isConfigured()) {
            if (!pickingDirectory) queuePendingDownloads();
            viewModel.refresh();
            if (adapter != null) adapter.notifyItemRangeChanged(0, adapter.getItemCount());
        }
        if (libraryTracks != null && selectedDestination == R.id.nav_all_tracks) libraryTracks.load();
        if (folders != null && selectedDestination == R.id.nav_folders) folders.load();
    }

    private void setupToolbarActions() {
        setSupportActionBar(binding.toolbar);
    }

    @Override protected void onMiniPlayerPlayPause() {
        if (selectedDestination == R.id.nav_all_tracks) {
            LibraryTracksContent.focusPlayingTrack(binding.allTracksLibrary);
        } else if (selectedDestination == R.id.nav_folders && folders != null) {
            folders.focusPlayingTrack();
        }
    }

    @Override public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main_menu, menu);
        return true;
    }

    @Override public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == R.id.action_about) {
            showAboutDialog();
            return true;
        }
        if (item.getItemId() == R.id.action_settings) {
            startActivity(new Intent(this, SettingsActivity.class));
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void setupPlaylistList() {
        adapter = new PlaylistAdapter(new PlaylistAdapter.IListener() {
            @Override public void onPlaylistSelected(PlaylistSummary playlist) { openPlaylist(playlist); }
            @Override public void onSyncRequested(PlaylistSummary playlist) {
                if (!viewModel.isPreparingSync() && !playlistActions.isBusy()) {
                    var target = actionTarget(playlist);
                    UiPrompts.confirm(MainActivity.this, R.string.sync_playlist,
                            getString(R.string.sync_playlist_question, playlist.getName()), R.string.sync,
                            () -> playlistActions.perform(PlaylistActions.Action.SYNC, target));
                }
            }
            @Override public void onDeleteRequested(PlaylistSummary playlist) { confirmDelete(playlist); }
            @Override public void onRenameRequested(PlaylistSummary playlist) {
                if (playlistActions.isBusy() || viewModel.isPreparingSync() || playlist.isRemote()) return;
                AddToPlaylistSheet.promptName(MainActivity.this, R.string.rename_playlist, R.string.rename,
                        playlist.getName(), name -> playlistActions.rename(actionTarget(playlist), playlist.getName(), name));
            }
            @Override public void onMergeRequested(PlaylistSummary source, PlaylistSummary target) {
                confirmMerge(source, target);
            }
        });
        binding.playlistList.setLayoutManager(new LinearLayoutManager(this));
        binding.playlistList.setAdapter(adapter);
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (selectedDestination == R.id.nav_folders) {
                    if (!folders.goUp()) showDestination(R.id.nav_home);
                } else {
                    finish();
                }
            }
        });
    }

    private void setupActions() {
        bottomNavigation().setOnItemReselectedListener(item -> {});
        bottomNavigation().setOnItemSelectedListener(item -> {
            com.audiopile.app.ui.common.TapFeedback.click(bottomNavigation());
            showDestination(item.getItemId());
            return true;
        });
        binding.sortButton.setEnabled(false);
        binding.playlistSourceButton.setOnClickListener(view -> {
            PopupMenu menu = UiPrompts.popup(this, view);
            menu.inflate(R.menu.playlist_source_menu);
            menu.getMenu().findItem(viewModel.isShowingRemotePlaylists()
                    ? R.id.source_remote : R.id.source_local).setChecked(true);
            menu.setOnMenuItemClickListener(item -> {
                viewModel.selectPlaylistSource(item.getItemId() == R.id.source_remote);
                playlistRefresh.update();
                return true;
            });
            menu.show();
        });
        binding.syncPlaylistsButton.setOnClickListener(view -> {
            com.audiopile.app.ui.common.TapFeedback.click(view);
            UiPrompts.confirm(this, R.string.sync_remote_playlists,
                    getString(R.string.sync_all_playlists_question), R.string.sync,
                    viewModel::refreshRemotePlaylists);
        });
        binding.newPlaylistButton.setOnClickListener(view -> {
            if (viewModel.isShowingRemotePlaylists()) {
                com.audiopile.app.ui.common.TapFeedback.click(view);
                showAddDownloadDialog(this::addRemoteLinks);
            } else if (viewModel.isConfigured()) {
                AddToPlaylistSheet.promptName(this, name -> addToPlaylist.createPlaylist(name, null));
            }
        });
        binding.sortButton.setOnClickListener(view -> {
            viewModel.toggleSort();
            updateSortButton();
        });
    }

    private void observePlaylists() {
        viewModel.getPlaylists().observe(this, state -> {
            binding.progress.setVisibility(
                    state.getStatus() == UiState.Status.LOADING ? View.VISIBLE : View.GONE);
            List<PlaylistSummary> playlists = state.getData();
            if (playlists != null) {
                adapter.submitList(playlists);
                binding.playlistCount.setText(getString(R.string.playlist_count, playlists.size()));
                boolean empty = playlists.isEmpty();
                binding.emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
                binding.playlistList.setVisibility(empty ? View.GONE : View.VISIBLE);
                binding.sortButton.setEnabled(playlists.size() > 1);
            }
            if (state.getStatus() == UiState.Status.ERROR && state.getMessage() != null) {
                Snackbar.make(binding.getRoot(), state.getMessage(), Snackbar.LENGTH_LONG).show();
            }
            renderPlaylistHeader();
            updateSortButton();
        });
    }

    private void renderPlaylistHeader() {
        boolean remote = viewModel.isShowingRemotePlaylists();
        binding.playlistSourceButton.setText(remote ? R.string.remote_playlists : R.string.local_playlists);
        binding.emptyTitle.setText(remote ? R.string.no_remote_playlists : R.string.no_playlists);
        binding.emptyDetail.setText(remote ? R.string.no_remote_playlists_detail : R.string.no_playlists_detail);
        binding.sortButton.setContentDescription(getString(
                remote ? R.string.sort_remote_playlists : R.string.sort_playlists));
        binding.syncPlaylistsButton.setVisibility(remote ? View.VISIBLE : View.GONE);
        binding.syncPlaylistsButton.setEnabled(remote && viewModel.isConfigured()
                && !viewModel.isPreparingSync() && !playlistActions.isBusy());
        binding.syncPlaylistsButton.setAlpha(binding.syncPlaylistsButton.isEnabled() ? 1f : 0.38f);
        binding.newPlaylistButton.setContentDescription(getString(remote ? R.string.add_download : R.string.new_playlist));
        binding.newPlaylistButton.setEnabled(remote
                ? !viewModel.isPreparingSync() && !playlistActions.isBusy() : viewModel.isConfigured());
    }

    private void updateSortButton() {
        binding.sortButton.setText(viewModel.isAscending()
                ? R.string.sort_ascending
                : R.string.sort_descending);
    }

    private void launchDirectoryPicker() {
        if (pickingDirectory) return;
        if (viewModel.isConfigured() && (!jobsLoaded || unfinishedJobs)) {
            Snackbar.make(binding.getRoot(), R.string.configuration_locked, Snackbar.LENGTH_LONG).show();
            return;
        }
        pickingDirectory = true;
        directoryPicker.launch(LibraryPreferences.defaultRootUri());
    }

    private void onDirectorySelected(Uri uri) {
        pickingDirectory = false;
        if (uri == null) {
            if (!pendingDownloadUrls.isEmpty()) showDirectoryPrompt(R.string.library_not_configured);
            return;
        }
        int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        java.util.concurrent.locks.ReentrantLock lock =
                ((AudiopileApplication) getApplication()).getLibraryConfigurationLock();
        if (!lock.tryLock()) {
            showDirectoryResultError(R.string.configuration_locked);
            return;
        }
        try {
            if (viewModel.isConfigured() && unfinishedJobs) {
                Snackbar.make(binding.getRoot(), R.string.configuration_locked, Snackbar.LENGTH_LONG).show();
                return;
            }
            getContentResolver().takePersistableUriPermission(uri, flags);
            viewModel.configureDirectory(uri);
        } catch (SecurityException exception) {
            showDirectoryResultError(R.string.storage_error);
            return;
        } finally {
            lock.unlock();
        }
        queuePendingDownloads();
    }

    private void openPlaylist(PlaylistSummary playlist) {
        Intent intent = playlist.isRemote()
                ? PlaylistActivity.createRemoteIntent(this, playlist.getRemotePlaylist())
                : PlaylistActivity.createIntent(this, playlist.getDocumentUri(), playlist.getName());
        startActivity(intent);
    }

    private void observeRemoteSync() {
        viewModel.getSyncRequests().observe(this, event -> {
            UiState<List<PlaylistLink>> state = event == null ? null : event.consume();
            if (state == null) return;
            renderPlaylistHeader();
            if (state.getStatus() == UiState.Status.SUCCESS) {
                if (state.getData().isEmpty()) {
                    Snackbar.make(binding.getRoot(), R.string.no_remote_sync, Snackbar.LENGTH_LONG).show();
                } else if (new LibraryPreferences(this).getLibraryRoot() == null) {
                    Snackbar.make(binding.getRoot(), R.string.library_not_configured, Snackbar.LENGTH_LONG).show();
                } else {
                    ImportJobs.syncAll(this, new LibraryPreferences(this).getLibraryRoot());
                    showQueuedDownloads(getString(R.string.remote_sync_queued));
                }
            } else if (state.getStatus() == UiState.Status.ERROR) {
                Snackbar.make(binding.getRoot(), state.getMessage(), Snackbar.LENGTH_LONG).show();
            }
        });
    }

    private PlaylistActions.Target actionTarget(PlaylistSummary playlist) {
        return new PlaylistActions.Target(playlist.isRemote()
                ? playlist.getRemotePlaylist().url() : playlist.getDocumentUri(), playlist.isRemote());
    }

    private void confirmDelete(PlaylistSummary playlist) {
        if (playlistActions.isBusy() || viewModel.isPreparingSync()) return;
        UiPrompts.dialog(this).setTitle(R.string.delete_playlist)
                .setMessage(getString(playlist.isRemote() ? R.string.delete_remote_playlist_question
                        : R.string.delete_local_playlist_question, playlist.getName()))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete, (dialog, which) -> {
                    if (!viewModel.isPreparingSync()) {
                        playlistActions.perform(PlaylistActions.Action.DELETE, actionTarget(playlist));
                    }
                }).show();
    }

    /** Confirm the drop destination before combining local membership and removing the source.
     * Cancelling leaves both playlist documents untouched.
     */
    private void confirmMerge(PlaylistSummary source, PlaylistSummary target) {
        if (playlistActions.isBusy() || viewModel.isPreparingSync()) return;
        UiPrompts.dialog(this).setTitle(R.string.merge_playlists)
                .setMessage(getString(R.string.merge_playlists_question, source.getName(), target.getName()))
                .setNegativeButton(R.string.no, null)
                .setPositiveButton(R.string.yes, (dialog, which) -> {
                    if (!viewModel.isPreparingSync()) playlistActions.merge(actionTarget(source), actionTarget(target));
                }).show();
    }

    private void observePlaylistActions() {
        playlistActions.getResults().observe(this, event -> {
            UiState<PlaylistActions.Outcome> state = event == null ? null : event.consume();
            if (state == null) return;
            renderPlaylistHeader();
            if (state.getStatus() == UiState.Status.SUCCESS) {
                PlaylistActions.Outcome outcome = state.getData();
                if (outcome == PlaylistActions.Outcome.DELETED || outcome == PlaylistActions.Outcome.MERGED
                        || outcome == PlaylistActions.Outcome.RENAMED) {
                    viewModel.refresh();
                    Snackbar.make(binding.getRoot(), PlaylistActionsViewModel.message(outcome),
                            Snackbar.LENGTH_SHORT).show();
                } else {
                    showQueuedDownloads(getString(PlaylistActionsViewModel.message(outcome)));
                }
            } else if (state.getStatus() == UiState.Status.ERROR) {
                viewModel.refresh();
                Snackbar.make(binding.getRoot(), state.getMessage(), Snackbar.LENGTH_LONG).show();
            }
        });
    }

    private void showAboutDialog() {
        UiPrompts.dialog(this)
                .setTitle(R.string.app_name)
                .setMessage(R.string.about_description)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra("show_downloads", false)) showDownloads(true);
        else if (intent.hasExtra(EXTRA_DESTINATION)) {
            showDestination(intent.getIntExtra(EXTRA_DESTINATION, R.id.nav_home));
        }
        acceptShare(intent);
    }

    private void setupDownloads() {
        WorkManager manager = WorkManager.getInstance(this);
        LibraryPreferences preferences = new LibraryPreferences(this);
        DownloadJobAdapter.IActions actions = new DownloadJobAdapter.IActions() {
            @Override public void cancel(WorkInfo job) { manager.cancelWorkById(job.getId()); }
            @Override public void retry(WorkInfo job) {
                ImportJobs.retry(MainActivity.this, job);
            }
            @Override public void remove(WorkInfo job) { removeDownload(job, preferences); }
        };
        downloadJobs = new DownloadJobAdapter(actions);
        binding.jobsList.setLayoutManager(new LinearLayoutManager(this));
        binding.jobsList.setAdapter(downloadJobs);
        binding.addDownloadButton.setOnClickListener(view -> showAddDownloadDialog(this::queueDownloads));
        new ItemTouchHelper(new DownloadJobSwipeCallback(downloadJobs, actions,
                job -> ImportJobs.canRemove(downloadWork, job))).attachToRecyclerView(binding.jobsList);
        manager.getWorkInfosByTagLiveData(ImportJobs.TAG).observe(this, work -> {
            downloadWork = List.copyOf(work);
            jobsLoaded = true;
            boolean previouslyActive = unfinishedJobs;
            unfinishedJobs = work.stream().anyMatch(job -> !job.getState().isFinished());
            renderDownloadJobs(preferences);
            if (previouslyActive && !unfinishedJobs && viewModel.isConfigured()) viewModel.refresh();
        });
    }

    /** Bind searchable local audio independently of playlist-source selection.
     * Track taps start the native service with the displayed results as its queue.
     */
    private void setupLibraryTracks() {
        binding.artistsButton.setOnClickListener(view -> openLibraryBrowser(
                com.audiopile.app.ui.common.LibraryGroups.Kind.ARTISTS, view));
        binding.albumsButton.setOnClickListener(view -> openLibraryBrowser(
                com.audiopile.app.ui.common.LibraryGroups.Kind.ALBUMS, view));
        binding.genresButton.setOnClickListener(view -> openLibraryBrowser(
                com.audiopile.app.ui.common.LibraryGroups.Kind.GENRES, view));
        addToPlaylist = new ViewModelProvider(this).get(AddToPlaylistViewModel.class);
        playlistSheet = AddToPlaylistSheet.bind(this, binding.getRoot(), addToPlaylist,
                created -> viewModel.refresh(), added -> viewModel.refresh());
        LibraryTracksContent.bind(binding.allTracksLibrary, this, libraryTracks, false, libraryTracks::play,
                track -> {
                    String root = libraryRoot();
                    if (root != null) addToPlaylist.choose(root, track.getRelativePlaylistPath());
                });
        AudioFileActions.bind(this, binding.getRoot(), libraryTracks, () -> {
            libraryTracks.load();
            viewModel.refresh();
        });
    }

    private void openLibraryBrowser(com.audiopile.app.ui.common.LibraryGroups.Kind kind, View source) {
        com.audiopile.app.ui.common.TapFeedback.click(source);
        startActivity(com.audiopile.app.ui.library.LibraryBrowseActivity.createIntent(this, kind));
    }

    private void showDownloads(boolean downloads) {
        showDestination(downloads ? R.id.nav_downloads : R.id.nav_home);
    }

    private String libraryRoot() {
        Uri root = new LibraryPreferences(this).getLibraryRoot();
        return root == null ? null : root.toString();
    }

    /** Switch bottom-navigation content without changing playlist mode.
     * Hidden track search state is retained; visible library rows refresh on entry.
     */
    private void showDestination(int destination) {
        if (destination != R.id.nav_all_tracks && destination != R.id.nav_downloads
                && destination != R.id.nav_folders) destination = R.id.nav_home;
        if (destinationShown && destination == selectedDestination) return;
        if (destination != selectedDestination && (selectedDestination == R.id.nav_all_tracks
                || selectedDestination == R.id.nav_folders)) {
            binding.allTracksLibrary.searchInput.clearFocus();
            if (folders != null) folders.clearSearchFocus();
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(binding.getRoot().getWindowToken(), 0);
        }
        if (destination == R.id.nav_folders && folders == null) {
            var content = ActivityLibraryFoldersBinding.inflate(
                    getLayoutInflater(), binding.foldersContent, true);
            folders = new LibraryFoldersContent(this, content, () -> showDestination(R.id.nav_home));
        }
        selectedDestination = destination;
        destinationShown = true;
        setLandscapeContent(destination == R.id.nav_all_tracks || destination == R.id.nav_folders,
                destination == R.id.nav_folders ? folders.header() : null);
        binding.toolbar.setVisibility(destination == R.id.nav_home ? View.VISIBLE : View.GONE);
        binding.playlistsContent.setVisibility(destination == R.id.nav_home ? View.VISIBLE : View.GONE);
        binding.downloadsContent.setVisibility(destination == R.id.nav_downloads ? View.VISIBLE : View.GONE);
        binding.allTracksContent.setVisibility(destination == R.id.nav_all_tracks ? View.VISIBLE : View.GONE);
        binding.foldersContent.setVisibility(destination == R.id.nav_folders ? View.VISIBLE : View.GONE);
        selectNavigationDestination(destination);
        if (getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) {
            if (destination == R.id.nav_all_tracks) libraryTracks.load();
            if (destination == R.id.nav_folders) folders.load();
        }
    }

    @Override protected void onSaveInstanceState(@NonNull Bundle outState) {
        outState.putInt("destination", selectedDestination);
        outState.putStringArrayList(STATE_PENDING_DOWNLOADS, new ArrayList<>(pendingDownloadUrls));
        outState.putBoolean(STATE_PICKING_DIRECTORY, pickingDirectory);
        super.onSaveInstanceState(outState);
    }

    private void renderDownloadJobs(LibraryPreferences preferences) {
        List<WorkInfo> sorted = new ArrayList<>(ImportJobs.visibleAttempts(
                downloadWork, preferences.getRemovedDownloadJobs()));
        sorted.sort(java.util.Comparator.comparing((WorkInfo job) -> job.getState().isFinished())
                .thenComparing(ImportJobs::created, java.util.Comparator.reverseOrder()));
        downloadJobs.submitList(sorted);
    }

    /** Remove a finished logical record from the UI while retaining work history and all files.
     * Persist the choice immediately and allow the snackbar action to restore its tile.
     */
    private void removeDownload(WorkInfo job, LibraryPreferences preferences) {
        if (!ImportJobs.canRemove(downloadWork, job)) {
            renderDownloadJobs(preferences);
            return;
        }
        String identity = ImportJobs.identity(job);
        preferences.setDownloadJobRemoved(identity, true);
        renderDownloadJobs(preferences);
        Snackbar.make(binding.downloadsContent, R.string.download_record_removed, Snackbar.LENGTH_LONG)
                .setAction(R.string.undo, view -> {
                    preferences.setDownloadJobRemoved(identity, false);
                    renderDownloadJobs(preferences);
                }).show();
    }

    /** Handle links added from remote playlists: playlists are added or synced there, audio goes to Downloads. */
    private void addRemoteLinks(List<SharedLink> links) {
        List<SharedLink> audio = links.stream().filter(link -> link.type() == LinkType.AUDIO).toList();
        if (!viewModel.isConfigured() || audio.size() == links.size()) {
            queueDownloads(links);
            return;
        }
        playlistActions.addOrSync(links.stream().filter(link -> link.type() == LinkType.PLAYLIST)
                .map(SharedLink::playlist).toList());
        if (!audio.isEmpty()) queueDownloads(audio);
    }

    /** Use the same link prompt from either tab, keeping each queue action at its caller. */
    private void showAddDownloadDialog(java.util.function.Consumer<List<SharedLink>> submit) {
        AddDownloadDialog.show(this, ((AudiopileApplication) getApplication()).getPlaylistImporters(), submit);
    }

    private void acceptShare(Intent intent) {
        if (intent == null || (!Intent.ACTION_SEND.equals(intent.getAction())
                && !Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction()))) return;
        List<CharSequence> texts = new ArrayList<>();
        if (intent.getExtras() != null) {
            Object value = intent.getExtras().get(Intent.EXTRA_TEXT);
            if (value instanceof CharSequence text) texts.add(text);
            if (value instanceof ArrayList<?> list) {
                for (Object item : list) if (item instanceof CharSequence text) texts.add(text);
            }
        }
        if (intent.getClipData() != null) {
            for (int index = 0; index < intent.getClipData().getItemCount(); index++) {
                android.content.ClipData.Item item = intent.getClipData().getItemAt(index);
                if (item.getText() != null) texts.add(item.getText());
                if (item.getUri() != null) texts.add(item.getUri().toString());
            }
        }
        List<SharedLink> urls = ((AudiopileApplication) getApplication()).getPlaylistImporters().sharedLinks(texts);
        if (urls.isEmpty()) {
            Snackbar.make(binding.getRoot(), R.string.invalid_share, Snackbar.LENGTH_LONG).show();
            return;
        }
        queueDownloads(urls);
    }

    /** Queue validated playlist and audio links once a library is available.
     * First-time shares and pasted links use the existing picker before WorkManager starts.
     */
    private void queueDownloads(List<SharedLink> links) {
        if (!viewModel.isConfigured()) {
            for (SharedLink link : links) pendingDownloadUrls.add(link.url());
            showDownloads(true);
            launchDirectoryPicker();
            return;
        }
        ImportJobs.enqueue(this, links);
        showQueuedDownloads(getResources().getQuantityString(R.plurals.downloads_queued, links.size(), links.size()));
    }

    /** Submit the deferred links once the selected folder is accessible.
     * Clear the pending list so later lifecycle callbacks cannot queue it again.
     */
    private void queuePendingDownloads() {
        if (pendingDownloadUrls.isEmpty()) return;
        List<SharedLink> links = ((AudiopileApplication) getApplication()).getPlaylistImporters()
                .sharedLinks(pendingDownloadUrls);
        pendingDownloadUrls.clear();
        queueDownloads(links);
    }

    /** Report a folder setup error and offer another attempt when downloads are waiting. */
    private void showDirectoryResultError(int message) {
        if (pendingDownloadUrls.isEmpty()) {
            Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_LONG).show();
        } else {
            showDirectoryPrompt(message);
        }
    }

    /** Keep the one-time folder prompt actionable so retrying needs no new share or paste.
     * The same picker is reopened and the pending links are retained.
     */
    private void showDirectoryPrompt(int message) {
        Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_INDEFINITE)
                .setAction(R.string.choose_directory, view -> launchDirectoryPicker()).show();
    }

    private void showQueuedDownloads(String message) {
        showDownloads(true);
        Snackbar.make(binding.downloadsContent, message, Snackbar.LENGTH_LONG).show();
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS);
        }
    }

}
