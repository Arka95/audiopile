package com.audiopile.app.ui.home;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.databinding.ActivityDownloadsBinding;
import com.audiopile.app.jobs.ImportJobs;
import com.audiopile.app.ui.common.AddDownloadDialog;
import com.audiopile.app.ui.common.NavigationActivity;
import com.audiopile.app.ui.common.TapFeedback;
import com.audiopile.core.model.SharedLink;
import com.google.android.material.snackbar.Snackbar;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Lists queued, running and finished downloads, including songs being added to a playlist, with Cancel, Retry and
 * remove. Links can be added here. WorkManager owns the work itself.
 */
public final class DownloadsActivity extends NavigationActivity {
    private static final String EXTRA_MESSAGE = "downloads_message";
    private ActivityDownloadsBinding binding;
    private LibraryPreferences preferences;
    private DownloadJobAdapter adapter;
    private List<WorkInfo> work = List.of();
    private final ActivityResultLauncher<String> notificationPermission = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> {});

    /** Opens Downloads, reusing a screen that is already open. A message such as "2 downloads queued" is shown once. */
    public static Intent createIntent(Context context, String message) {
        return new Intent(context, DownloadsActivity.class).putExtra(EXTRA_MESSAGE, message)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        binding = ActivityDownloadsBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        preferences = new LibraryPreferences(this);
        setupJobs();
        binding.addDownloadButton.setOnClickListener(view -> AddDownloadDialog.show(this,
                ((AudiopileApplication) getApplication()).getPlaylistImporters(), this::addLinks));
        binding.backButton.setOnClickListener(view -> {
            TapFeedback.click(view);
            getOnBackPressedDispatcher().onBackPressed();
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            /** Opened from a notification there is no screen behind this one, so Back leads to the home screen. */
            @Override public void handleOnBackPressed() {
                if (isTaskRoot()) startActivity(new Intent(DownloadsActivity.this, MainActivity.class));
                finish();
            }
        });
        if (state == null) showMessage(getIntent().getStringExtra(EXTRA_MESSAGE));
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        showMessage(intent.getStringExtra(EXTRA_MESSAGE));
    }

    /** Binds the list with its row actions and swipe, and follows the jobs as they change. */
    private void setupJobs() {
        DownloadJobAdapter.IActions actions = new DownloadJobAdapter.IActions() {
            @Override public void cancel(WorkInfo job) {
                WorkManager.getInstance(DownloadsActivity.this).cancelWorkById(job.getId());
            }
            @Override public void retry(WorkInfo job) { ImportJobs.retry(DownloadsActivity.this, job); }
            @Override public void remove(WorkInfo job) { removeDownload(job); }
        };
        adapter = new DownloadJobAdapter(actions);
        binding.jobsList.setLayoutManager(new LinearLayoutManager(this));
        binding.jobsList.setAdapter(adapter);
        new ItemTouchHelper(new DownloadJobSwipeCallback(adapter, actions,
                job -> ImportJobs.canRemove(work, job))).attachToRecyclerView(binding.jobsList);
        ImportJobs.downloads(this).observe(this, updated -> {
            work = List.copyOf(updated);
            renderJobs();
        });
    }

    /** Shows unfinished downloads first, then the newest. */
    private void renderJobs() {
        List<WorkInfo> sorted = new ArrayList<>(
                ImportJobs.visibleAttempts(work, preferences.getRemovedDownloadJobs()));
        sorted.sort(Comparator.comparing((WorkInfo job) -> job.getState().isFinished())
                .thenComparing(ImportJobs::created, Comparator.reverseOrder()));
        adapter.submitList(sorted);
    }

    /** Remove a finished logical record from the UI while retaining work history and all files.
     * Persist the choice immediately and allow the snackbar action to restore its tile.
     */
    private void removeDownload(WorkInfo job) {
        if (!ImportJobs.canRemove(work, job)) {
            renderJobs();
            return;
        }
        String identity = ImportJobs.identity(job);
        preferences.setDownloadJobRemoved(identity, true);
        renderJobs();
        Snackbar.make(binding.downloadsContent, R.string.download_record_removed, Snackbar.LENGTH_LONG)
                .setAction(R.string.undo, view -> {
                    preferences.setDownloadJobRemoved(identity, false);
                    renderJobs();
                }).show();
    }

    /** Queues pasted links. Without a library folder they go to the home screen like a share from another app,
     * because that screen asks for the folder and keeps the links until it is chosen.
     */
    private void addLinks(List<SharedLink> links) {
        if (preferences.getLibraryRoot() == null) {
            startActivity(new Intent(this, MainActivity.class).setAction(Intent.ACTION_SEND)
                    .putExtra(Intent.EXTRA_TEXT,
                            links.stream().map(SharedLink::url).collect(Collectors.joining("\n")))
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            return;
        }
        ImportJobs.enqueue(this, links);
        showMessage(getResources().getQuantityString(R.plurals.downloads_queued, links.size(), links.size()));
    }

    /** Shows what was just queued and asks for permission to show its progress as a notification. */
    private void showMessage(String message) {
        if (message == null) return;
        Snackbar.make(binding.downloadsContent, message, Snackbar.LENGTH_LONG).show();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }
}
