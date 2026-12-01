package com.audiopile.app.ui.home;

import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.ActionBarDrawerToggle;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.GravityCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.databinding.ActivityMainBinding;
import com.audiopile.app.ui.common.UiState;
import com.audiopile.app.ui.common.ScreenInsets;
import com.audiopile.app.ui.playlist.PlaylistActivity;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.tabs.TabLayout;
import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.data.catalog.CatalogStores;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.importing.Playlist;
import com.audiopile.app.jobs.ImportJobs;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends AppCompatActivity {
    private ActivityMainBinding binding;
    private MainViewModel viewModel;
    private PlaylistAdapter adapter;
    private ActionBarDrawerToggle drawerToggle;
    private boolean jobsLoaded;
    private boolean unfinishedJobs;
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
        ScreenInsets.apply(getWindow(), binding.mainContent);
        ScreenInsets.apply(getWindow(), binding.navigationView);

        viewModel = new ViewModelProvider(this).get(MainViewModel.class);
        setupToolbarAndDrawer();
        setupPlaylistList();
        setupActions();
        observePlaylists();
        setupBackNavigation();
        renderDirectoryStatus();
        setupDownloads();
        observeSettings();
        if (getIntent().getBooleanExtra("show_downloads", false)) binding.tabs.selectTab(binding.tabs.getTabAt(1));
        if (savedInstanceState == null) acceptShare(getIntent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (viewModel != null && viewModel.isConfigured()) {
            viewModel.refresh();
        }
    }

    private void setupToolbarAndDrawer() {
        setSupportActionBar(binding.toolbar);
        drawerToggle = new ActionBarDrawerToggle(
                this,
                binding.drawerLayout,
                binding.toolbar,
                R.string.drawer_open,
                R.string.drawer_close);
        binding.drawerLayout.addDrawerListener(drawerToggle);
        drawerToggle.syncState();
        binding.navigationView.setCheckedItem(R.id.nav_home);
        binding.navigationView.setNavigationItemSelectedListener(item -> {
            int itemId = item.getItemId();
            binding.drawerLayout.closeDrawer(GravityCompat.START);
            if (itemId == R.id.nav_load) {
                if (viewModel.isConfigured()) viewModel.refresh(); else launchDirectoryPicker();
                return true;
            }
            if (itemId == R.id.nav_sync) {
                if (viewModel.isConfigured()) {
                    viewModel.refresh();
                } else {
                    launchDirectoryPicker();
                }
                return true;
            }
            if (itemId == R.id.nav_about) {
                showAboutDialog();
                return true;
            }
            if (itemId == R.id.nav_backend) {
                chooseBackend();
                return true;
            }
            if (itemId == R.id.nav_parallel_downloads) {
                chooseParallelDownloads();
                return true;
            }
            return itemId == R.id.nav_home;
        });
    }

    private void setupPlaylistList() {
        adapter = new PlaylistAdapter(this::openPlaylist);
        binding.playlistList.setLayoutManager(new LinearLayoutManager(this));
        binding.playlistList.setAdapter(adapter);
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START);
                } else {
                    finish();
                }
            }
        });
    }

    private void setupActions() {
        binding.sortButton.setEnabled(false);
        binding.chooseDirectoryButton.setOnClickListener(view -> launchDirectoryPicker());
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
            renderDirectoryStatus();
            updateSortButton();
        });
    }

    private void renderDirectoryStatus() {
        if (viewModel.isConfigured()) {
            binding.directoryStatus.setText(getString(
                    R.string.library_configured,
                    viewModel.getLibraryDisplayName()));
            binding.chooseDirectoryButton.setText(R.string.change_directory);
        } else {
            binding.directoryStatus.setText(R.string.library_not_configured);
            binding.chooseDirectoryButton.setText(R.string.choose_directory);
        }
    }

    private void updateSortButton() {
        binding.sortButton.setText(viewModel.isAscending()
                ? R.string.sort_ascending
                : R.string.sort_descending);
    }

    private void launchDirectoryPicker() {
        if (viewModel.isChangingSettings() || (viewModel.isConfigured() && (!jobsLoaded || unfinishedJobs))) {
            Snackbar.make(binding.getRoot(), R.string.configuration_locked, Snackbar.LENGTH_LONG).show();
            return;
        }
        directoryPicker.launch(LibraryPreferences.defaultRootUri());
    }

    private void onDirectorySelected(Uri uri) {
        if (uri == null) {
            return;
        }
        int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
        java.util.concurrent.locks.ReentrantLock lock =
                ((AudiopileApplication) getApplication()).getLibraryConfigurationLock();
        if (viewModel.isChangingSettings() || !lock.tryLock()) {
            Snackbar.make(binding.getRoot(), R.string.configuration_locked, Snackbar.LENGTH_LONG).show();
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
            Snackbar.make(binding.getRoot(), R.string.storage_error, Snackbar.LENGTH_LONG).show();
        } finally {
            lock.unlock();
        }
    }

    private void openPlaylist(PlaylistSummary playlist) {
        Intent intent = PlaylistActivity.createIntent(
                this,
                playlist.getDocumentUri(),
                playlist.getName());
        startActivity(intent);
    }

    private void showAboutDialog() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.app_name)
                .setMessage(R.string.about_description)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra("show_downloads", false)) binding.tabs.selectTab(binding.tabs.getTabAt(1));
        acceptShare(intent);
    }

    private void setupDownloads() {
        WorkManager manager = WorkManager.getInstance(this);
        DownloadJobAdapter jobs = new DownloadJobAdapter(new DownloadJobAdapter.Actions() {
            @Override public void cancel(WorkInfo job) { manager.cancelWorkById(job.getId()); }
            @Override public void retry(WorkInfo job, boolean failedOnly) {
                ImportJobs.retry(MainActivity.this, job, failedOnly);
            }
        });
        binding.jobsList.setLayoutManager(new LinearLayoutManager(this));
        binding.jobsList.setAdapter(jobs);
        manager.getWorkInfosByTagLiveData(ImportJobs.TAG).observe(this, work -> {
            jobsLoaded = true;
            boolean previouslyActive = unfinishedJobs;
            unfinishedJobs = work.stream().anyMatch(job -> !job.getState().isFinished());
            List<WorkInfo> sorted = new ArrayList<>(ImportJobs.latestAttempts(work));
            sorted.sort(java.util.Comparator.comparing((WorkInfo job) -> job.getState().isFinished())
                    .thenComparing(ImportJobs::created, java.util.Comparator.reverseOrder()));
            jobs.submitList(sorted);
            if (previouslyActive && !unfinishedJobs && viewModel.isConfigured()) viewModel.refresh();
        });
        binding.tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(TabLayout.Tab tab) {
                boolean downloads = tab.getPosition() == 1;
                binding.playlistsContent.setVisibility(downloads ? View.GONE : View.VISIBLE);
                binding.jobsHint.setVisibility(downloads ? View.VISIBLE : View.GONE);
                binding.jobsList.setVisibility(downloads ? View.VISIBLE : View.GONE);
            }
            @Override public void onTabUnselected(TabLayout.Tab tab) {}
            @Override public void onTabReselected(TabLayout.Tab tab) {}
        });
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
        List<Playlist> urls = ((AudiopileApplication) getApplication()).getPlaylistImporters().fromText(texts);
        if (urls.isEmpty()) {
            Snackbar.make(binding.getRoot(), R.string.invalid_share, Snackbar.LENGTH_LONG).show();
            return;
        }
        ImportJobs.enqueue(this, urls, false);
        binding.tabs.selectTab(binding.tabs.getTabAt(1));
        Snackbar.make(binding.getRoot(), getString(R.string.jobs_queued, urls.size()), Snackbar.LENGTH_LONG).show();
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!viewModel.isConfigured()) {
            Snackbar.make(binding.getRoot(), R.string.library_not_configured, Snackbar.LENGTH_LONG)
                    .setAction(R.string.choose_directory, view -> launchDirectoryPicker()).show();
        }
    }

    private void chooseBackend() {
        if (!jobsLoaded || unfinishedJobs || viewModel.isChangingSettings()) {
            Snackbar.make(binding.getRoot(), R.string.configuration_locked, Snackbar.LENGTH_LONG).show();
            return;
        }

        CatalogStores.Backend current = new LibraryPreferences(this).getBackend();
        new AlertDialog.Builder(this).setTitle(R.string.catalog_backend)
                .setSingleChoiceItems(new String[]{getString(R.string.backend_sqlite), getString(R.string.backend_csv)},
                        current == CatalogStores.Backend.SQLITE ? 0 : 1, (dialog, choice) -> {
                            dialog.dismiss();
                            CatalogStores.Backend selected = choice == 0 ? CatalogStores.Backend.SQLITE : CatalogStores.Backend.CSV;
                            if (selected != current) viewModel.changeBackend(selected);
                        }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void chooseParallelDownloads() {
        LibraryPreferences preferences = new LibraryPreferences(this);
        String[] choices = new String[com.audiopile.app.importing.DownloadBatches.HARD_MAX];
        for (int index = 0; index < choices.length; index++) choices[index] = Integer.toString(index + 1);
        new AlertDialog.Builder(this).setTitle(R.string.max_parallel_downloads)
                .setSingleChoiceItems(choices, preferences.getMaxParallelDownloads() - 1, (dialog, selected) -> {
                    preferences.setMaxParallelDownloads(selected + 1);
                    dialog.dismiss();
                    Snackbar.make(binding.getRoot(), R.string.parallel_downloads_detail, Snackbar.LENGTH_LONG).show();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void observeSettings() {
        viewModel.getSettings().observe(this, state -> {
            int message = switch (state.getStatus()) {
                case LOADING -> R.string.backend_updating;
                case SUCCESS -> R.string.backend_updated;
                case ERROR -> R.string.backend_failed;
                default -> 0;
            };
            if (message != 0) Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_LONG).show();
        });
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        drawerToggle.onConfigurationChanged(newConfig);
    }

}
