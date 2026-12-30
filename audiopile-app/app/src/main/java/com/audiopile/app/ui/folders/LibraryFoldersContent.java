package com.audiopile.app.ui.folders;

import android.os.Bundle;
import android.os.Parcelable;
import android.util.SparseArray;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;

import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.databinding.ActivityLibraryFoldersBinding;
import com.audiopile.app.ui.common.AddToPlaylistSheet;
import com.audiopile.app.ui.common.AddToPlaylistViewModel;
import com.audiopile.app.ui.common.LibraryTracksContent;
import com.audiopile.app.ui.common.LibraryTracksViewModel;
import com.audiopile.app.ui.common.AudioFileActions;
import com.audiopile.app.ui.common.TapFeedback;

/** Retains folder browsing content independently of the activity's navigation shell. */
public final class LibraryFoldersContent {
    public static final String VIEW_MODEL_KEY = "folders_library";
    private final ActivityLibraryFoldersBinding binding;
    private final LibraryTracksViewModel viewModel;
    private final AddToPlaylistSheet playlistSheet;

    /** Bind folder-specific models once while reusing shared track rows and file actions.
     * The owner retains directory/search state separately from its All Tracks destination.
     */
    public LibraryFoldersContent(AppCompatActivity owner, ActivityLibraryFoldersBinding binding,
                                 Runnable leaveFolders) {
        this.binding = binding;
        var models = new ViewModelProvider(owner);
        viewModel = models.get(VIEW_MODEL_KEY, LibraryTracksViewModel.class);
        if (!viewModel.isFolderBrowsing()) viewModel.openFolder("Music");
        var playlists = models.get("folders_playlists", AddToPlaylistViewModel.class);
        playlistSheet = AddToPlaylistSheet.bind(owner, binding.getRoot(), playlists, created -> {}, added -> {});
        binding.libraryTracks.searchBox.setHint(R.string.search_folders_and_tracks);
        LibraryTracksContent.bind(binding.libraryTracks, owner, viewModel, false, viewModel::play, track -> {
            var root = new LibraryPreferences(owner).getLibraryRoot();
            if (root != null) playlists.choose(root.toString(), track.getRelativePlaylistPath());
        });
        AudioFileActions.bind(owner, binding.getRoot(), viewModel, viewModel::load);
        viewModel.getTracks().observe(owner, state -> binding.folderPath.setText(viewModel.getFolderPath()));
        binding.backButton.setOnClickListener(view -> {
            TapFeedback.click(view);
            if (!goUp()) leaveFolders.run();
        });
        retainViewState(owner);
    }

    /** Save folder widgets separately from the identical IDs in All Tracks.
     * The owner restores this hierarchy only after the folder content has been bound.
     */
    private void retainViewState(AppCompatActivity owner) {
        binding.getRoot().setSaveFromParentEnabled(false);
        var registry = owner.getSavedStateRegistry();
        Bundle restored = registry.consumeRestoredStateForKey(VIEW_MODEL_KEY);
        if (restored != null) {
            SparseArray<Parcelable> views = restored.getSparseParcelableArray("views");
            if (views != null) binding.getRoot().restoreHierarchyState(views);
        }
        registry.registerSavedStateProvider(VIEW_MODEL_KEY, () -> {
            var state = new Bundle();
            var views = new SparseArray<Parcelable>();
            binding.getRoot().saveHierarchyState(views);
            state.putSparseParcelableArray("views", views);
            return state;
        });
    }

    /** Return the existing folder header for optional landscape docking.
     * Its original parent is restored when another destination becomes visible.
     */
    public View header() {
        return binding.folderHeader;
    }

    /** Refresh indexed files without replacing the bound content or search state.
     * The model publishes cached rows while its background reconciliation runs.
     */
    public void load() {
        viewModel.load();
    }

    /** Move to the parent folder and reset its list position.
     * False lets the host leave the Folders destination when already at Music.
     */
    public boolean goUp() {
        if (!viewModel.goUpFolder()) return false;
        binding.libraryTracks.trackList.scrollToPosition(0);
        return true;
    }

    /** Release the hidden destination's text focus before switching tabs.
     * The host owns dismissing the keyboard for the shared window.
     */
    public void clearSearchFocus() {
        binding.libraryTracks.searchInput.clearFocus();
    }

    /** Focus the playing folder row when the persistent mini-player is used.
     * Shared row logic accounts for directory entries preceding tracks.
     */
    public void focusPlayingTrack() {
        LibraryTracksContent.focusPlayingTrack(binding.libraryTracks);
    }
}
