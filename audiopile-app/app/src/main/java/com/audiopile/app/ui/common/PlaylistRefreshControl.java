package com.audiopile.app.ui.common;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.jobs.PlaylistRefreshJobs;
import com.google.android.material.snackbar.Snackbar;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Shares lifecycle-aware pull animation and durable refresh observation across playlist screens. */
public final class PlaylistRefreshControl {
    private final AppCompatActivity owner;
    private final SwipeRefreshLayout swipe;
    private final BooleanSupplier remoteMode;
    private final Runnable reloaded;
    private final Set<UUID> observed = new HashSet<>();
    private List<WorkInfo> latest = List.of();
    private AlertDialog confirmation;

    public PlaylistRefreshControl(AppCompatActivity owner, SwipeRefreshLayout swipe,
                                  BooleanSupplier remoteMode, Runnable reloaded) {
        this.owner = owner;
        this.swipe = swipe;
        this.remoteMode = remoteMode;
        this.reloaded = reloaded;
        swipe.setColorSchemeResources(R.color.audiopile_primary);
        swipe.setOnRefreshListener(() -> {
            TapFeedback.tick(swipe);
            refresh();
        });
        WorkManager.getInstance(owner).getWorkInfosByTagLiveData(PlaylistRefreshJobs.TAG).observe(owner, work -> {
            latest = work;
            update();
        });
        owner.getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override public void onDestroy(LifecycleOwner lifecycleOwner) {
                if (confirmation != null) {
                    confirmation.setOnDismissListener(null);
                    confirmation.dismiss();
                    confirmation = null;
                }
            }
        });
    }

    /** Match the visible spinner to the selected library/mode without stopping background work.
     * Finished jobs reload visible content once and report their safe summary.
     */
    public void update() {
        var root = new LibraryPreferences(owner).getLibraryRoot();
        String rootTag = root == null ? "" : PlaylistRefreshJobs.rootTag(root.toString());
        boolean refreshing = false;
        boolean completed = false;
        String message = null;
        for (WorkInfo job : latest) {
            if (!job.getTags().contains(rootTag)) continue;
            boolean currentMode = PlaylistRefreshJobs.isRemote(job) == remoteMode.getAsBoolean();
            if (!job.getState().isFinished()) {
                observed.add(job.getId());
                refreshing |= currentMode;
            } else if (observed.remove(job.getId())) {
                completed = true;
                if (currentMode) {
                    message = job.getOutputData().getString("message");
                    if (message == null) message = owner.getString(R.string.playlist_refresh_failed);
                }
            }
        }
        swipe.setRefreshing(refreshing);
        if (completed) reloaded.run();
        if (message != null) Snackbar.make(swipe, message, Snackbar.LENGTH_LONG).show();
    }

    /** Confirm a metadata-only refresh before creating any background work.
     * Capture the library and mode at the gesture; cancellation restores the actual job indicator.
     */
    public void refresh() {
        var root = new LibraryPreferences(owner).getLibraryRoot();
        if (root == null) {
            swipe.setRefreshing(false);
            Snackbar.make(swipe, R.string.library_not_configured, Snackbar.LENGTH_LONG).show();
            return;
        }
        boolean remote = remoteMode.getAsBoolean();
        update();
        if (confirmation != null || latest.stream().anyMatch(job -> !job.getState().isFinished()
                && job.getTags().contains(PlaylistRefreshJobs.rootTag(root.toString()))
                && PlaylistRefreshJobs.isRemote(job) == remote)) return;
        confirmation = UiPrompts.confirm(owner, R.string.refresh_playlists,
                owner.getString(remote ? R.string.refresh_remote_playlists_question
                        : R.string.refresh_local_playlists_question), R.string.refresh, () -> {
                    if (!root.equals(new LibraryPreferences(owner).getLibraryRoot())) {
                        Snackbar.make(swipe, R.string.refresh_library_changed, Snackbar.LENGTH_LONG).show();
                        return;
                    }
                    swipe.setRefreshing(true);
                    observed.add(PlaylistRefreshJobs.enqueue(owner, root.toString(), remote).getId());
                });
        confirmation.setOnDismissListener(ignored -> {
            confirmation = null;
            if (!owner.isDestroyed()) update();
        });
    }
}
