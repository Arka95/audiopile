package com.audiopile.app.ui.folders;

import android.os.Bundle;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ActivityLibraryFoldersBinding;
import com.audiopile.app.ui.common.NavigationActivity;

/** Browses indexed Music directories in the selected library with shared track actions. */
public final class LibraryFoldersActivity extends NavigationActivity {
    private LibraryFoldersContent folders;

    @Override protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        var binding = ActivityLibraryFoldersBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        setTitle(R.string.folders_tab);
        folders = new LibraryFoldersContent(this, binding, this::finish);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (!folders.goUp()) finish();
            }
        });
        setLandscapeContent(true, binding.folderHeader);
    }

    @Override protected void onResume() {
        super.onResume();
        selectNavigationDestination(R.id.nav_folders);
        folders.load();
    }

    @Override protected void onMiniPlayerPlayPause() {
        folders.focusPlayingTrack();
    }
}
