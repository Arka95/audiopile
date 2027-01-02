package com.audiopile.app.ui.common;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.jobs.FillDetailsJobs;
import com.google.android.material.snackbar.Snackbar;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Shares file-action confirmation, sharing, filling missing details, and refreshing a screen after files change. */
public final class AudioFileActions {
    /** Jobs started by this process whose result has not been shown yet; used on the main thread only. */
    private static final Set<UUID> awaited = new HashSet<>();

    private AudioFileActions() {}

    public static void request(Context context, LibraryTracksViewModel model, LocalAudioMenu.Action action,
                               String path, String title) {
        request(context, model, action, path, title, null);
    }

    /** Confirm deletion, then act against the captured library root so playback and the
     * library cache drop the same Audio; a null root uses the selected library.
     */
    public static void request(Context context, LibraryTracksViewModel model, LocalAudioMenu.Action action,
                               String path, String title, String expectedRoot) {
        if (action == LocalAudioMenu.Action.DELETE) {
            var builder = UiPrompts.dialog(context);
            var preventDownload = new com.google.android.material.checkbox.MaterialCheckBox(builder.getContext());
            preventDownload.setText(R.string.prevent_future_downloads);
            preventDownload.setChecked(true);
            builder.setTitle(R.string.delete_audio)
                    .setMessage(context.getString(R.string.delete_audio_question, title))
                    .setView(preventDownload)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.delete,
                            (dialog, which) -> model.performFileAction(
                                    path, action, expectedRoot, preventDownload.isChecked()))
                    .show();
        } else model.performFileAction(path, action, expectedRoot);
    }

    /** Queues filling the missing details of a local playlist's audio, listed in Downloads, and says that it started. */
    public static void fillPlaylist(AppCompatActivity activity, View root, String playlistUri, String name) {
        android.net.Uri library = new LibraryPreferences(activity).getLibraryRoot();
        if (library == null) return;
        await(root, FillDetailsJobs.playlist(activity, library.toString(), playlistUri, name));
    }

    /** Says that a job started and remembers to show its result. */
    private static void await(View root, UUID job) {
        awaited.add(job);
        Snackbar.make(root, R.string.fill_details_running, Snackbar.LENGTH_SHORT).show();
    }

    /**
     * Runs {@code onChanged} once on this screen for each job that ends while the screen exists, and shows the result
     * of each job once, on whichever screen is visible then.
     */
    private static void observeFilledDetails(AppCompatActivity activity, View root, Runnable onChanged) {
        Set<UUID> handled = new HashSet<>();
        boolean[] first = {true};
        WorkManager.getInstance(activity).getWorkInfosByTagLiveData(FillDetailsJobs.TAG).observe(activity, jobs -> {
            boolean changed = false;
            String message = null;
            Set<UUID> latest = new HashSet<>();
            for (UUID job : awaited) latest.add(FillDetailsJobs.latest(job, jobs));
            awaited.clear();
            awaited.addAll(latest);
            for (WorkInfo job : jobs) {
                if (!job.getState().isFinished()) continue;
                if (handled.add(job.getId())) changed = true;
                if (awaited.remove(job.getId())) {
                    message = job.getOutputData().getString("message");
                    if (message == null) message = activity.getString(R.string.fill_details_cancelled);
                }
            }
            if (changed && !first[0]) onChanged.run();
            first[0] = false;
            if (message != null) Snackbar.make(root, message, Snackbar.LENGTH_LONG).show();
        });
    }

    /** Deliver each completed action once and refresh the current file-backed view after files change.
     * Android chooses external handlers; failed actions leave navigation and selection intact.
     */
    public static void bind(AppCompatActivity activity, View root, LibraryTracksViewModel model,
                            Runnable onChanged) {
        observeFilledDetails(activity, root, onChanged);
        model.getFileActions().observe(activity, event -> {
            var state = event == null ? null : event.consume();
            if (state == null) return;
            if (state.getStatus() == UiState.Status.SUCCESS) {
                var result = state.getData();
                if (result.action() == LocalAudioMenu.Action.DELETE) {
                    onChanged.run();
                    Snackbar.make(root, R.string.audio_deleted, Snackbar.LENGTH_SHORT).show();
                    return;
                }
                if (result.action() == LocalAudioMenu.Action.FILL_DETAILS) {
                    await(root, result.job());
                    return;
                }
                try {
                    activity.startActivity(result.intent());
                    return;
                } catch (ActivityNotFoundException | SecurityException ignored) {}
            }
            Snackbar.make(root, state.getMessage() == null
                    ? activity.getString(R.string.file_action_unavailable) : state.getMessage(),
                    Snackbar.LENGTH_LONG).show();
        });
    }
}
