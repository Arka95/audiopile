package com.audiopile.app.ui.settings;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.work.WorkManager;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryLocation;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.databinding.ActivitySettingsBinding;
import com.audiopile.core.DeveloperOptions;
import com.audiopile.core.importing.DownloadBatches;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.model.AudioSettings;
import com.audiopile.app.jobs.ImportJobs;
import com.audiopile.app.ui.common.ScreenInsets;
import com.google.android.material.snackbar.Snackbar;
import com.audiopile.app.ui.common.UiPrompts;
import com.audiopile.app.recommendations.RecommendationSettings;
import java.text.NumberFormat;

/** Dedicated library and download configuration with active-job protection. */
public final class SettingsActivity extends AppCompatActivity {
    private ActivitySettingsBinding binding;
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
        setTitle(R.string.menu_settings);
        binding.backButton.setOnClickListener(clicked -> {
            com.audiopile.app.ui.common.TapFeedback.click(clicked);
            getOnBackPressedDispatcher().onBackPressed();
        });
        binding.chooseDirectoryButton.setOnClickListener(view -> directoryPicker.launch(LibraryPreferences.defaultRootUri()));
        binding.parallelButton.setOnClickListener(view -> chooseParallelDownloads());
        configureAudioSettings();
        configureRecommendationSettings();
        configureDeveloperOptions();
        WorkManager.getInstance(this).getWorkInfosByTagLiveData(ImportJobs.TAG).observe(this, work -> {
            jobsLoaded = true;
            unfinishedJobs = work.stream().anyMatch(job -> !job.getState().isFinished());
            render();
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
        binding.chooseDirectoryButton.setEnabled(jobsLoaded && (!configured || !unfinishedJobs));
        binding.parallelButton.setText(NumberFormat.getIntegerInstance().format(preferences.getMaxParallelDownloads()));
        AudioSettings audio = preferences.getAudioSettings();
        binding.preferredFormatDropdown.setText(audioFormatLabel(audio.format()), false);
        binding.preferredBitrateDropdown.setText(getString(R.string.audio_bitrate_kbps, audio.bitrateKbps()), false);
        binding.downloadCoverArtSwitch.setChecked(audio.downloadCoverArt());
        var recommendations = preferences.getRecommendationSettings();
        binding.recommendationsEnabledSwitch.setChecked(recommendations.enabled());
        binding.recommendationCountButton.setEnabled(recommendations.enabled());
        binding.recommendationCountButton.setText(
                NumberFormat.getIntegerInstance().format(recommendations.trackCount()));
        ViewCompat.setStateDescription(binding.recommendationCountButton,
                binding.recommendationCountButton.getText());
        DeveloperOptions developer = preferences.getDeveloperOptions();
        binding.developerDatabaseStagingSwitch.setChecked(developer.databaseStaging());
        binding.developerRecordPerformanceSwitch.setChecked(developer.recordPerformance());
        binding.configurationStatus.setVisibility(unfinishedJobs ? View.VISIBLE : View.GONE);
    }

    /** Apply a newly granted library root under the shared configuration lock.
     * First-time access can unblock waiting jobs; established libraries cannot change during imports.
     */
    private void onDirectorySelected(Uri uri) {
        if (uri == null) return;
        AudiopileApplication app = (AudiopileApplication) getApplication();
        java.util.concurrent.locks.ReentrantLock lock = app.getLibraryConfigurationLock();
        if (!lock.tryLock()) {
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
            render();
        } catch (SecurityException exception) {
            Snackbar.make(binding.getRoot(), R.string.storage_error, Snackbar.LENGTH_LONG).show();
        } finally {
            lock.unlock();
        }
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

    /** Bind format, bitrate and optional cover art controls to next-job preferences.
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
                    formats[index], current.bitrateKbps(), current.downloadCoverArt()));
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
                    current.format(), AudioSettings.BITRATES.get(index), current.downloadCoverArt()));
            render();
        });
        binding.downloadCoverArtSwitch.setOnCheckedChangeListener((button, enabled) -> {
            AudioSettings current = preferences.getAudioSettings();
            if (current.downloadCoverArt() != enabled) {
                preferences.setAudioSettings(new AudioSettings(current.format(), current.bitrateKbps(), enabled));
            }
        });
    }

    /** Use the existing switch and choice dialog styles without changing permanent download jobs. */
    private void configureRecommendationSettings() {
        binding.recommendationsEnabledSwitch.setOnCheckedChangeListener((button, enabled) -> {
            var current = preferences.getRecommendationSettings();
            if (current.enabled() != enabled) {
                preferences.setRecommendationSettings(new RecommendationSettings(enabled, current.trackCount()));
                render();
            }
        });
        binding.recommendationCountButton.setOnClickListener(clicked -> {
            String[] counts = new String[RecommendationSettings.MAX_COUNT - RecommendationSettings.MIN_COUNT + 1];
            for (int i = 0; i < counts.length; i++) {
                counts[i] = NumberFormat.getIntegerInstance().format(i + RecommendationSettings.MIN_COUNT);
            }
            UiPrompts.dialog(this).setTitle(R.string.recommended_track_count)
                    .setSingleChoiceItems(counts,
                            preferences.getRecommendationSettings().trackCount() - RecommendationSettings.MIN_COUNT,
                            (dialog, selected) -> {
                                var current = preferences.getRecommendationSettings();
                                preferences.setRecommendationSettings(new RecommendationSettings(
                                        current.enabled(), selected + RecommendationSettings.MIN_COUNT));
                                dialog.dismiss();
                                render();
                            }).setNegativeButton(android.R.string.cancel, null).show();
        });
    }

    /** Binds the two Developer option switches; each persists only when its value changes, for the next Sync. */
    private void configureDeveloperOptions() {
        binding.developerDatabaseStagingSwitch.setOnCheckedChangeListener((button, enabled) -> {
            DeveloperOptions current = preferences.getDeveloperOptions();
            if (current.databaseStaging() != enabled) {
                preferences.setDeveloperOptions(new DeveloperOptions(enabled, current.recordPerformance()));
            }
        });
        binding.developerRecordPerformanceSwitch.setOnCheckedChangeListener((button, enabled) -> {
            DeveloperOptions current = preferences.getDeveloperOptions();
            if (current.recordPerformance() != enabled) {
                preferences.setDeveloperOptions(new DeveloperOptions(current.databaseStaging(), enabled));
            }
        });
    }

    private String audioFormatLabel(AudioFormat format) {
        return getString(format == AudioFormat.M4A ? R.string.audio_format_m4a : R.string.audio_format_webm);
    }
}
