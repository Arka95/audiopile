package com.audiopile.app.ui.settings;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.work.WorkManager;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.catalog.CatalogStores;
import com.audiopile.app.data.catalog.DriveCatalogRefresh;
import com.audiopile.app.data.storage.LibraryLocation;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.databinding.ActivitySettingsBinding;
import com.audiopile.core.importing.DownloadBatches;
import com.audiopile.app.importing.audio.AudioFormat;
import com.audiopile.app.importing.audio.AudioSettings;
import com.audiopile.app.jobs.ImportJobs;
import com.audiopile.app.ui.common.ScreenInsets;
import com.audiopile.app.ui.common.UiState;
import com.google.android.material.snackbar.Snackbar;
import com.audiopile.app.ui.common.UiPrompts;
import com.audiopile.app.recommendations.RecommendationSettings;
import java.text.NumberFormat;

/** Dedicated library, catalog and download configuration with active-job protection. */
public final class SettingsActivity extends AppCompatActivity {
    private ActivitySettingsBinding binding;
    private SettingsViewModel viewModel;
    private LibraryPreferences preferences;
    private boolean jobsLoaded;
    private boolean unfinishedJobs;
    private final ActivityResultLauncher<Uri> directoryPicker = registerForActivityResult(
            new ActivityResultContracts.OpenDocumentTree(), this::onDirectorySelected);

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivitySettingsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        ScreenInsets.apply(getWindow(), binding.getRoot());
        preferences = new LibraryPreferences(this);
        viewModel = new ViewModelProvider(this).get(SettingsViewModel.class);
        setTitle(R.string.menu_settings);
        binding.backButton.setOnClickListener(clicked -> {
            com.audiopile.app.ui.common.TapFeedback.click(clicked);
            getOnBackPressedDispatcher().onBackPressed();
        });
        binding.chooseDirectoryButton.setOnClickListener(view -> directoryPicker.launch(LibraryPreferences.defaultRootUri()));
        binding.backendButton.setOnClickListener(view -> chooseBackend());
        binding.parallelButton.setOnClickListener(view -> chooseParallelDownloads());
        configureAudioSettings();
        configureRecommendationSettings();
        WorkManager.getInstance(this).getWorkInfosByTagLiveData(ImportJobs.TAG).observe(this, work -> {
            jobsLoaded = true;
            unfinishedJobs = work.stream().anyMatch(job -> !job.getState().isFinished());
            render();
        });
        viewModel.getSettings().observe(this, state -> {
            render();
            int message = switch (state.getStatus()) {
                case LOADING -> R.string.backend_updating;
                case SUCCESS -> R.string.backend_updated;
                case ERROR -> R.string.backend_failed;
                default -> 0;
            };
            if (message != 0) Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_LONG).show();
        });
        viewModel.getDriveRefresh().observe(this, event -> {
            UiState<DriveCatalogRefresh.Outcome> state = event == null ? null : event.consume();
            if (state == null) return;
            int message = state.getStatus() == UiState.Status.ERROR ? R.string.drive_catalog_failed
                    : switch (state.getData()) {
                        case LOADED_DRIVE_CATALOG -> R.string.drive_catalog_loaded;
                        case EXPORTED_PHONE_CATALOG -> R.string.drive_catalog_saved;
                        case SKIPPED_ACTIVE_IMPORTS -> R.string.drive_catalog_skipped;
                        case INVALID_DRIVE_CATALOG -> R.string.drive_catalog_invalid;
                        case CONFLICTING_CATALOGS -> R.string.drive_catalog_conflict;
                        default -> 0;
                    };
            if (message != 0) Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_LONG).show();
        });
        render();
    }

    private void render() {
        boolean configured = preferences.getLibraryRoot() != null;
        AudiopileApplication app = (AudiopileApplication) getApplication();
        binding.directoryStatus.setText(configured ? getString(R.string.library_configured,
                app.getPlaylistRepository().getLibraryDisplayName()) : getString(R.string.library_not_configured));
        binding.usbStorageNote.setVisibility(configured
                && LibraryLocation.isUsbStorage(this, preferences.getLibraryRoot()) ? View.VISIBLE : View.GONE);
        binding.chooseDirectoryButton.setText(configured ? R.string.change_directory : R.string.choose_folder);
        binding.chooseDirectoryButton.setEnabled(jobsLoaded && !viewModel.isChangingSettings()
                && (!configured || !unfinishedJobs));
        binding.backendButton.setEnabled(jobsLoaded && !unfinishedJobs && !viewModel.isChangingSettings());
        binding.backendButton.setText(preferences.getBackend() == CatalogStores.Backend.SQLITE
                ? R.string.backend_sqlite_short : R.string.backend_csv_short);
        binding.parallelButton.setText(NumberFormat.getIntegerInstance().format(preferences.getMaxParallelDownloads()));
        AudioSettings audio = preferences.getAudioSettings();
        binding.preferredFormatDropdown.setText(audioFormatLabel(audio.format()), false);
        binding.preferredBitrateDropdown.setText(getString(R.string.audio_bitrate_kbps, audio.bitrateKbps()), false);
        binding.downloadArtworkSwitch.setChecked(audio.downloadArtwork());
        var recommendations = preferences.getRecommendationSettings();
        binding.recommendationsEnabledSwitch.setChecked(recommendations.enabled());
        binding.recommendationCountButton.setEnabled(recommendations.enabled());
        binding.recommendationCountButton.setText(
                NumberFormat.getIntegerInstance().format(recommendations.songCount()));
        ViewCompat.setStateDescription(binding.recommendationCountButton,
                binding.recommendationCountButton.getText());
        binding.progress.setVisibility(viewModel.isChangingSettings() ? View.VISIBLE : View.GONE);
        binding.configurationStatus.setVisibility(unfinishedJobs ? View.VISIBLE : View.GONE);
    }

    /** Apply a newly granted library root under the shared configuration lock.
     * First-time access can unblock waiting jobs; established libraries cannot change during imports.
     */
    private void onDirectorySelected(Uri uri) {
        if (uri == null) return;
        AudiopileApplication app = (AudiopileApplication) getApplication();
        java.util.concurrent.locks.ReentrantLock lock = app.getLibraryConfigurationLock();
        if (viewModel.isChangingSettings() || !lock.tryLock()) {
            Snackbar.make(binding.getRoot(), R.string.configuration_locked, Snackbar.LENGTH_LONG).show();
            return;
        }
        try {
            if (preferences.getLibraryRoot() != null && (!jobsLoaded || unfinishedJobs)) {
                Snackbar.make(binding.getRoot(), R.string.configuration_locked, Snackbar.LENGTH_LONG).show();
                return;
            }
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            app.getPlaylistRepository().setLibraryRoot(uri);
            viewModel.refreshDriveCatalog();
            render();
        } catch (SecurityException exception) {
            Snackbar.make(binding.getRoot(), R.string.storage_error, Snackbar.LENGTH_LONG).show();
        } finally {
            lock.unlock();
        }
    }

    private void chooseBackend() {
        if (!jobsLoaded || unfinishedJobs || viewModel.isChangingSettings()) return;
        CatalogStores.Backend current = preferences.getBackend();
        UiPrompts.dialog(this).setTitle(R.string.catalog_backend)
                .setSingleChoiceItems(new String[]{getString(R.string.backend_sqlite), getString(R.string.backend_csv)},
                        current == CatalogStores.Backend.SQLITE ? 0 : 1, (dialog, choice) -> {
                            dialog.dismiss();
                            CatalogStores.Backend selected = choice == 0 ? CatalogStores.Backend.SQLITE : CatalogStores.Backend.CSV;
                            if (selected != current) viewModel.changeBackend(selected);
                        }).setNegativeButton(android.R.string.cancel, null).show();
    }

    private void chooseParallelDownloads() {
        String[] choices = new String[DownloadBatches.HARD_MAX];
        for (int index = 0; index < choices.length; index++) choices[index] = Integer.toString(index + 1);
        UiPrompts.dialog(this).setTitle(R.string.max_parallel_downloads)
                .setSingleChoiceItems(choices, preferences.getMaxParallelDownloads() - 1, (dialog, selected) -> {
                    preferences.setMaxParallelDownloads(selected + 1);
                    dialog.dismiss();
                    render();
                }).setNegativeButton(android.R.string.cancel, null).show();
    }

    /** Bind format, bitrate and optional artwork controls to next-job preferences.
     * Each job captures immutable settings so active imports keep their original choices.
     */
    private void configureAudioSettings() {
        AudioFormat[] formats = AudioFormat.values();
        String[] labels = new String[formats.length];
        for (int index = 0; index < formats.length; index++) labels[index] = audioFormatLabel(formats[index]);
        binding.preferredFormatDropdown.setSimpleItems(labels);
        binding.preferredFormatDropdown.setOnItemClickListener((parent, view, index, id) -> {
            AudioSettings current = preferences.getAudioSettings();
            preferences.setAudioSettings(new AudioSettings(
                    formats[index], current.bitrateKbps(), current.downloadArtwork()));
            render();
        });
        String[] bitrates = new String[AudioSettings.BITRATES.size()];
        for (int index = 0; index < bitrates.length; index++) {
            bitrates[index] = getString(R.string.audio_bitrate_kbps, AudioSettings.BITRATES.get(index));
        }
        binding.preferredBitrateDropdown.setSimpleItems(bitrates);
        binding.preferredBitrateDropdown.setOnItemClickListener((parent, view, index, id) -> {
            AudioSettings current = preferences.getAudioSettings();
            preferences.setAudioSettings(new AudioSettings(
                    current.format(), AudioSettings.BITRATES.get(index), current.downloadArtwork()));
            render();
        });
        binding.downloadArtworkSwitch.setOnCheckedChangeListener((button, enabled) -> {
            AudioSettings current = preferences.getAudioSettings();
            if (current.downloadArtwork() != enabled) {
                preferences.setAudioSettings(new AudioSettings(current.format(), current.bitrateKbps(), enabled));
            }
        });
    }

    /** Use the existing switch and choice dialog styles without changing permanent download jobs. */
    private void configureRecommendationSettings() {
        binding.recommendationsEnabledSwitch.setOnCheckedChangeListener((button, enabled) -> {
            var current = preferences.getRecommendationSettings();
            if (current.enabled() != enabled) {
                preferences.setRecommendationSettings(new RecommendationSettings(enabled, current.songCount()));
                render();
            }
        });
        binding.recommendationCountButton.setOnClickListener(clicked -> {
            String[] counts = new String[RecommendationSettings.MAX_COUNT - RecommendationSettings.MIN_COUNT + 1];
            for (int i = 0; i < counts.length; i++) {
                counts[i] = NumberFormat.getIntegerInstance().format(i + RecommendationSettings.MIN_COUNT);
            }
            UiPrompts.dialog(this).setTitle(R.string.recommended_song_count)
                    .setSingleChoiceItems(counts,
                            preferences.getRecommendationSettings().songCount() - RecommendationSettings.MIN_COUNT,
                            (dialog, selected) -> {
                                var current = preferences.getRecommendationSettings();
                                preferences.setRecommendationSettings(new RecommendationSettings(
                                        current.enabled(), selected + RecommendationSettings.MIN_COUNT));
                                dialog.dismiss();
                                render();
                            }).setNegativeButton(android.R.string.cancel, null).show();
        });
    }

    private String audioFormatLabel(AudioFormat format) {
        return getString(format == AudioFormat.M4A ? R.string.audio_format_m4a : R.string.audio_format_webm);
    }
}
