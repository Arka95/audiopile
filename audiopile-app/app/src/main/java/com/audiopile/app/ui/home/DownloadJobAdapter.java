package com.audiopile.app.ui.home;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import androidx.work.Data;
import androidx.work.WorkInfo;

import com.audiopile.app.R;
import com.audiopile.app.databinding.ItemImportJobBinding;
import com.audiopile.app.jobs.FillDetailsJobs;
import com.audiopile.app.jobs.ImportErrorCodes;
import com.audiopile.app.jobs.ImportJobs;
import com.audiopile.app.jobs.PlaylistRefreshJobs;
import com.audiopile.app.jobs.RecommendedSongWorker;
import com.audiopile.core.importing.ImportFailure;

/** Renders WorkManager state and persisted progress without owning background work. */
public final class DownloadJobAdapter extends ListAdapter<WorkInfo, DownloadJobAdapter.Holder> {
    public interface IActions {
        void cancel(WorkInfo job);
        void retry(WorkInfo job);
        void remove(WorkInfo job);
    }
    private final IActions actions;

    public DownloadJobAdapter(IActions actions) {
        super(new DiffUtil.ItemCallback<>() {
            @Override public boolean areItemsTheSame(@NonNull WorkInfo left, @NonNull WorkInfo right) {
                return ImportJobs.identity(left).equals(ImportJobs.identity(right));
            }
            @Override public boolean areContentsTheSame(@NonNull WorkInfo left, @NonNull WorkInfo right) {
                return left.equals(right);
            }
        });
        this.actions = actions;
    }

    @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        return new Holder(ItemImportJobBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override public void onBindViewHolder(@NonNull Holder holder, int position) {
        WorkInfo job = getItem(position);
        if (ImportJobs.isSongForPlaylist(job)) {
            bindSongForPlaylist(holder.binding, job);
            return;
        }
        if (FillDetailsJobs.isPlaylist(job)) {
            bindFilledPlaylist(holder.binding, job);
            return;
        }
        if (PlaylistRefreshJobs.isRemote(job)) {
            bindRefresh(holder.binding, job);
            return;
        }
        ItemImportJobBinding view = holder.binding;
        Context context = view.getRoot().getContext();
        Data data = job.getState().isFinished() ? job.getOutputData() : job.getProgress();
        boolean multiple = ImportJobs.isMultiple(job);
        boolean audio = ImportJobs.isAudio(job);
        String name = data.getString("name");
        view.jobName.setText(multiple ? syncTitle(context, job, data)
                : name == null || name.isBlank() ? ImportJobs.source(job) : name);
        String stage = data.getString("stage");
        boolean syncRunning = multiple && job.getState() == WorkInfo.State.RUNNING;
        int playlists = data.getInt("playlists", 0);
        int status = switch (job.getState()) {
            case CANCELLED -> R.string.job_cancelled;
            case FAILED -> R.string.job_failed;
            case SUCCEEDED -> "partial".equals(stage) ? (multiple ? R.string.job_partial_sync : R.string.job_partial)
                    : R.string.job_completed;
            case RUNNING -> stage == null ? R.string.job_queued
                    : "reading_playlist".equals(stage) ? R.string.job_reading
                    : "reading_audio".equals(stage) ? R.string.job_reading_audio
                    : "updating_playlists".equals(stage) ? R.string.job_publishing : R.string.job_downloading;
            default -> R.string.job_queued;
        };
        String error = data.getString("error_code");
        ImportFailure.Code code = ImportErrorCodes.parse(error).orElse(null);
        int specific = status == R.string.job_failed && code != null ? specificFailureMessage(code, audio) : 0;
        if (specific != 0) {
            view.jobStatus.setText(specific);
        } else {
            view.jobStatus.setText(status == R.string.job_failed
                    ? context.getString(status, error == null ? "unknown" : error) : context.getString(status));
        }
        if (syncRunning && playlists > 0) {
            view.jobStatus.setText(context.getString(R.string.job_sync_progress,
                    data.getInt("playlists_done", 0), playlists));
        }
        int total = data.getInt("total", 0);
        int completed = data.getInt("completed", 0);
        String detail = context.getString(syncRunning ? R.string.job_counts_running : R.string.job_counts,
                completed, total, data.getInt("downloaded", 0), data.getInt("reused", 0), data.getInt("failed", 0));
        detail += "\n" + context.getString(R.string.job_parallel_limit, data.getInt("parallel_limit", 1));
        if (job.getState() == WorkInfo.State.RUNNING) detail += activityLine(context, multiple, stage, name, data);
        if (multiple && data.getInt("playlists_failed", 0) > 0) {
            int failedPlaylists = data.getInt("playlists_failed", 0);
            detail += "\n" + context.getResources().getQuantityString(
                    R.plurals.sync_playlists_failed, failedPlaylists, failedPlaylists);
            String listed = data.getString("failed_playlists");
            if (listed != null && !listed.isBlank()) detail += failedPlaylistLines(context, listed);
        }
        if (!multiple && job.getState() == WorkInfo.State.SUCCEEDED && !data.getBoolean("count_verified", false)) {
            int expected = data.getInt("expected_count", -1);
            detail += "\n" + (expected > total
                    ? context.getString(R.string.job_source_limited, total, expected)
                    : context.getString(R.string.job_unverified));
        }
        if (audio) detail = audioDetail(context, job, data);
        view.jobDetail.setText(detail);
        view.jobDetail.setVisibility(detail.isEmpty() ? View.GONE : View.VISIBLE);
        boolean playlistBar = multiple && playlists > 0;
        view.jobProgress.setIndeterminate(!playlistBar && total == 0 && !job.getState().isFinished());
        view.jobProgress.setProgress(playlistBar ? Math.min(100, data.getInt("playlists_done", 0) * 100 / playlists)
                : total == 0 ? 0 : Math.min(100, (completed * 100 + data.getInt("percent", 0)) / total));
        bindAction(view, job, !audio && ImportJobs.hasImportedTracks(job) ? R.string.retry_failed : R.string.retry_import);
    }

    /** Fills the row of a song that is downloaded into a chosen playlist: its title, progress and that playlist. */
    private void bindSongForPlaylist(ItemImportJobBinding view, WorkInfo job) {
        Context context = view.getRoot().getContext();
        boolean finished = job.getState().isFinished();
        String title = RecommendedSongWorker.title(job);
        int percent = job.getProgress().getInt(RecommendedSongWorker.KEY_PROGRESS, -1);
        view.jobName.setText(title.isEmpty() ? RecommendedSongWorker.trackUrl(job) : title);
        view.jobStatus.setText(switch (job.getState()) {
            case CANCELLED -> context.getString(R.string.job_cancelled);
            case FAILED -> context.getString(R.string.job_song_failed);
            case SUCCEEDED -> context.getString(R.string.job_completed);
            case RUNNING -> percent < 0 ? context.getString(R.string.job_downloading)
                    : context.getString(R.string.job_song_percent, percent);
            default -> context.getString(R.string.job_queued);
        });
        view.jobDetail.setText(context.getString(job.getState() == WorkInfo.State.SUCCEEDED
                ? R.string.job_song_added : R.string.job_song_adding, RecommendedSongWorker.playlist(job)));
        view.jobDetail.setVisibility(finished && job.getState() != WorkInfo.State.SUCCEEDED ? View.GONE : View.VISIBLE);
        view.jobProgress.setIndeterminate(!finished && percent < 0);
        view.jobProgress.setProgress(job.getState() == WorkInfo.State.SUCCEEDED ? 100 : Math.max(0, percent));
        bindAction(view, job, R.string.retry_import);
    }

    /** Fills the row of a playlist whose missing details are looked up: how far it is, the current song, then the result. */
    private void bindFilledPlaylist(ItemImportJobBinding view, WorkInfo job) {
        Context context = view.getRoot().getContext();
        boolean finished = job.getState().isFinished();
        int done = FillDetailsJobs.done(job);
        int total = FillDetailsJobs.total(job);
        view.jobName.setText(FillDetailsJobs.name(job));
        view.jobStatus.setText(switch (job.getState()) {
            case CANCELLED -> R.string.fill_details_cancelled;
            case FAILED -> R.string.fill_details_stopped;
            case SUCCEEDED -> ImportJobs.canRetry(job) ? R.string.fill_details_stopped : R.string.fill_details_done;
            case RUNNING -> R.string.fill_details_running;
            default -> R.string.fill_details_waiting;
        });
        String title = job.getProgress().getString("title");
        String message = job.getOutputData().getString("message");
        String detail = finished ? message == null ? "" : message
                : total == 0 ? "" : title == null ? context.getString(R.string.fill_details_position, done, total)
                : context.getString(R.string.fill_details_progress, done + 1, total, title);
        view.jobDetail.setText(detail);
        view.jobDetail.setVisibility(detail.isEmpty() ? View.GONE : View.VISIBLE);
        view.jobProgress.setIndeterminate(!finished && total == 0);
        view.jobProgress.setProgress(job.getState() == WorkInfo.State.SUCCEEDED && !ImportJobs.canRetry(job) ? 100
                : total == 0 ? 0 : done * 100 / total);
        bindAction(view, job, R.string.fill_details_retry);
    }

    /** Fills the row of a refresh of the remote playlists: how many playlists are done and one being read, then the result. */
    private void bindRefresh(ItemImportJobBinding view, WorkInfo job) {
        Context context = view.getRoot().getContext();
        boolean finished = job.getState().isFinished();
        int done = job.getProgress().getInt("done", 0);
        int total = job.getProgress().getInt("total", 0);
        view.jobName.setText(R.string.refresh_remote_playlists);
        view.jobStatus.setText(switch (job.getState()) {
            case CANCELLED -> R.string.job_cancelled;
            case FAILED -> R.string.fill_details_stopped;
            case SUCCEEDED -> ImportJobs.canRetry(job) ? R.string.job_partial_sync : R.string.job_completed;
            case RUNNING -> R.string.updating_song_lists;
            default -> R.string.job_queued;
        });
        String message = job.getOutputData().getString("message");
        String detail = finished ? message == null ? "" : message
                : total == 0 ? "" : context.getString(R.string.refresh_progress,
                        done, total, job.getProgress().getString("name"));
        view.jobDetail.setText(detail);
        view.jobDetail.setVisibility(detail.isEmpty() ? View.GONE : View.VISIBLE);
        view.jobProgress.setIndeterminate(!finished && total == 0);
        view.jobProgress.setProgress(job.getState() == WorkInfo.State.SUCCEEDED ? 100
                : total == 0 ? 0 : done * 100 / total);
        bindAction(view, job, R.string.fill_details_retry);
    }

    /** Offers Cancel while the job is unfinished and the given retry afterwards, when it can be retried. */
    private void bindAction(ItemImportJobBinding view, WorkInfo job, int retryLabel) {
        boolean finished = job.getState().isFinished();
        view.jobAction.setVisibility(!finished || ImportJobs.canRetry(job) ? View.VISIBLE : View.GONE);
        view.jobAction.setText(finished ? retryLabel : R.string.cancel);
        view.jobAction.setOnClickListener(ignored -> {
            if (job.getState().isFinished()) actions.retry(job); else actions.cancel(job);
        });
    }

    /** Says where a finished audio came from and that it is in Favourites; empty for every other state of an audio job. */
    private static String audioDetail(Context context, WorkInfo job, Data data) {
        if (job.getState() != WorkInfo.State.SUCCEEDED) return "";
        return context.getString(data.getInt("reused", 0) > 0 ? R.string.job_audio_reused : R.string.job_audio_downloaded);
    }

    /**
     * The line that says what the running job did last: the Track being downloaded (with its attempt when it is
     * a real download), and for an all-playlists sync also the playlist being read or whose files are being
     * updated. Parallel workers share the job, so this is the latest activity of any of them. Empty when there is none.
     */
    private static String activityLine(Context context, boolean multiple, String stage, String name, Data data) {
        String title = data.getString("title");
        if (title != null && !title.isBlank()) {
            int attempt = data.getInt("attempt", 0);
            return "\n" + (attempt > 0 ? context.getString(R.string.job_current, title, attempt) : title);
        }
        if (!multiple || name == null || name.isBlank()) return "";
        if ("reading_playlist".equals(stage)) return "\n" + context.getString(R.string.job_reading_named, name);
        if ("updating_playlists".equals(stage)) return "\n" + context.getString(R.string.job_publishing_named, name);
        return "";
    }

    /**
     * Turns the stored "name · code" lines of the failed playlists into bullet lines "name: reason", where the
     * reason is a sentence for the codes a user can understand and the plain code otherwise.
     */
    private static String failedPlaylistLines(Context context, String listed) {
        StringBuilder lines = new StringBuilder();
        for (String line : listed.split("\n")) {
            int cut = line.lastIndexOf(" · ");
            String name = cut < 0 ? line : line.substring(0, cut);
            String code = cut < 0 ? "" : line.substring(cut + 3);
            ImportFailure.Code known = ImportErrorCodes.parse(code).orElse(null);
            int reason = known == null ? 0 : switch (known) {
                case SOURCE_INCOMPLETE -> R.string.sync_failure_incomplete;
                case STORAGE -> R.string.sync_failure_storage;
                case SOURCE_FORMAT_CHANGED -> R.string.sync_failure_format;
                case SOURCE_UNAVAILABLE -> R.string.sync_failure_unavailable;
                default -> 0;
            };
            lines.append("\n• ").append(context.getString(R.string.sync_playlist_failure, name,
                    reason == 0 ? code : context.getString(reason)));
        }
        return lines.toString();
    }

    /**
     * Titles the all-playlists Sync tile with the number of playlists it covers ("Syncing 5 playlists" while it is
     * unfinished, "Synced 5 playlists" afterwards); the count is stored with the progress and the final output, and a
     * generic title is used before the first progress arrives.
     */
    private static String syncTitle(Context context, WorkInfo job, Data data) {
        int playlists = data.getInt("playlists", 0);
        if (playlists == 0) return context.getString(R.string.sync_all_title);
        return context.getResources().getQuantityString(job.getState().isFinished()
                ? R.plurals.sync_playlists_done : R.plurals.sync_playlists_running, playlists, playlists);
    }

    /** Returns the string resource that explains a code the user can act on, or 0 when the generic failed text applies. */
    private static int specificFailureMessage(ImportFailure.Code code, boolean audio) {
        return switch (code) {
            case SOURCE_FORMAT_CHANGED -> audio ? R.string.job_audio_format_changed : R.string.job_format_changed;
            case SOURCE_UNAVAILABLE -> audio ? R.string.job_audio_unavailable : 0;
            case SOURCE_INCOMPLETE -> R.string.job_source_incomplete;
            case DRIVE_STORE_INVALID -> R.string.drive_store_invalid;
            default -> 0;
        };
    }

    static final class Holder extends RecyclerView.ViewHolder {
        private final ItemImportJobBinding binding;
        Holder(ItemImportJobBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
