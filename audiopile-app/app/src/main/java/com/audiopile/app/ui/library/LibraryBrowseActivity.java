package com.audiopile.app.ui.library;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;

import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.databinding.ActivityLibraryBrowseBinding;
import com.audiopile.app.ui.common.AddToPlaylistSheet;
import com.audiopile.app.ui.common.AddToPlaylistViewModel;
import com.audiopile.app.ui.common.LibraryGroupAdapter;
import com.audiopile.app.ui.common.LibraryGroups;
import com.audiopile.app.ui.common.LibraryTracksContent;
import com.audiopile.app.ui.common.LibraryTracksViewModel;
import com.audiopile.app.ui.common.NavigationActivity;
import com.audiopile.app.ui.common.AudioFileActions;
import com.audiopile.app.ui.common.TapFeedback;

/** Browses artists, albums or genres, then their playable tracks using the shared library index. */
public final class LibraryBrowseActivity extends NavigationActivity {
    private static final String EXTRA_KIND = "library_group_kind";
    private ActivityLibraryBrowseBinding binding;
    private LibraryTracksViewModel viewModel;
    private AddToPlaylistSheet playlistSheet;

    /** Open one metadata browser without replacing All Tracks search or navigation state. */
    public static Intent createIntent(Context context, LibraryGroups.Kind kind) {
        return new Intent(context, LibraryBrowseActivity.class).putExtra(EXTRA_KIND, kind.name());
    }

    @Override protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        binding = ActivityLibraryBrowseBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        viewModel = new ViewModelProvider(this).get(LibraryTracksViewModel.class);
        if (viewModel.getGroupKind() == null) {
            String kind = getIntent().getStringExtra(EXTRA_KIND);
            viewModel.browseGroups(kind == null ? LibraryGroups.Kind.ARTISTS : LibraryGroups.Kind.valueOf(kind), null);
        }
        var playlists = new ViewModelProvider(this).get(AddToPlaylistViewModel.class);
        playlistSheet = AddToPlaylistSheet.bind(this, binding.getRoot(), playlists, created -> {}, added -> {});
        LibraryTracksContent.bind(binding.libraryTracks, this, viewModel, false, viewModel::play, track -> {
            var root = new LibraryPreferences(this).getLibraryRoot();
            if (root != null) playlists.choose(root.toString(), track.getRelativePlaylistPath());
        });
        AudioFileActions.bind(this, binding.getRoot(), viewModel, viewModel::load);
        viewModel.getTracks().observe(this, ignored -> renderHeader());
        binding.backButton.setOnClickListener(view -> {
            TapFeedback.click(view);
            getOnBackPressedDispatcher().onBackPressed();
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (viewModel.getSelectedGroup() == null) finish();
                else {
                    viewModel.browseGroups(viewModel.getGroupKind(), null);
                    binding.libraryTracks.trackList.scrollToPosition(0);
                }
            }
        });
        setLandscapeContent(true, binding.browseHeader);
    }

    private void renderHeader() {
        var kind = viewModel.getGroupKind();
        boolean index = viewModel.getSelectedGroup() == null;
        String title = index ? getString(LibraryGroupAdapter.title(kind)) : viewModel.getGroupName();
        if (title.isBlank()) title = getString(LibraryGroupAdapter.unknown(kind));
        setTitle(title);
        binding.browseTitle.setText(title);
        binding.libraryTracks.searchBox.setHint(!index ? R.string.search_tracks : switch (kind) {
            case ARTISTS -> R.string.search_artists;
            case ALBUMS -> R.string.search_albums;
            case GENRES -> R.string.search_genres;
        });
    }

    @Override protected void onResume() {
        super.onResume();
        selectNavigationDestination(R.id.nav_all_tracks);
        viewModel.load();
    }

    @Override protected void onMiniPlayerPlayPause() {
        LibraryTracksContent.focusPlayingTrack(binding.libraryTracks);
    }
}
