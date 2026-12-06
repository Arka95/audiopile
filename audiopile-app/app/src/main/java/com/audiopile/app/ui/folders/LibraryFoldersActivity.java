package com.audiopile.app.ui.folders;

import android.os.Bundle;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;

import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.databinding.ActivityLibraryFoldersBinding;
import com.audiopile.app.ui.common.LibrarySongsContent;
import com.audiopile.app.ui.common.LibrarySongsViewModel;
import com.audiopile.app.ui.common.NavigationActivity;
import com.audiopile.app.ui.common.SongFileActions;
import com.audiopile.app.ui.common.TapFeedback;
import com.audiopile.app.ui.common.AddToPlaylistSheet;
import com.audiopile.app.ui.common.AddToPlaylistViewModel;

/** Browses indexed Music directories in the selected library with shared song actions. */
public final class LibraryFoldersActivity extends NavigationActivity {
    private ActivityLibraryFoldersBinding binding;
    private LibrarySongsViewModel viewModel;
    private AddToPlaylistSheet playlistSheet;

    @Override protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityLibraryFoldersBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        setTitle(R.string.folders_tab);
        viewModel = new ViewModelProvider(this).get(LibrarySongsViewModel.class);
        if (!viewModel.isFolderBrowsing()) viewModel.openFolder("Music");
        var playlists = new ViewModelProvider(this).get(AddToPlaylistViewModel.class);
        playlistSheet = AddToPlaylistSheet.bind(this, binding.getRoot(), playlists, created -> {}, added -> {});
        binding.librarySongs.searchBox.setHint(R.string.search_folders_and_songs);
        LibrarySongsContent.bind(binding.librarySongs, this, viewModel, false, viewModel::play, track -> {
            var root = new LibraryPreferences(this).getLibraryRoot();
            if (root != null) playlists.choose(root.toString(), track.getRelativePlaylistPath());
        });
        SongFileActions.bind(this, binding.getRoot(), viewModel, viewModel::load);
        viewModel.getTracks().observe(this, state -> binding.folderPath.setText(viewModel.getFolderPath()));
        binding.backButton.setOnClickListener(view -> {
            TapFeedback.click(view);
            getOnBackPressedDispatcher().onBackPressed();
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (!viewModel.goUpFolder()) finish();
                else binding.librarySongs.songList.scrollToPosition(0);
            }
        });
        setLandscapeContent(true, binding.folderHeader);
    }

    @Override protected void onResume() {
        super.onResume();
        selectNavigationDestination(R.id.nav_folders);
        viewModel.load();
    }

    @Override protected void onMiniPlayerPlayPause() {
        LibrarySongsContent.focusPlayingSong(binding.librarySongs);
    }
}
