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
import com.audiopile.app.jobs.ImportErrorCodes;
import com.audiopile.app.jobs.ImportJobs;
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
        ItemImportJobBinding view = holder.binding;
        Context context = view.getRoot().getContext();
        Data data = job.getState().isFinished() ? job.getOutputData() : job.getProgress();
        boolean multiple = ImportJobs.isMultiple(job);
        String name = data.getString("name");
        view.jobName.setText(multiple ? syncTitle(context, job, data)
                : name == null || name.isBlank() ? ImportJobs.source(job) : name);
        String stage = data.getString("stage");
        int status = switch (job.getState()) {
            case CANCELLED -> R.string.job_cancelled;
            case FAILED -> R.string.job_failed;
            case SUCCEEDED -> "partial".equals(stage) ? R.string.job_partial : R.string.job_completed;
            case RUNNING -> "reading_playlist".equals(stage) ? R.string.job_reading
                    : "updating_playlists".equals(stage) ? R.string.job_publishing : R.string.job_downloading;
            default -> R.string.job_queued;
        };
        String error = data.getString("error_code");
        ImportFailure.Code code = ImportErrorCodes.parse(error).orElse(null);
        int specific = status == R.string.job_failed && code != null ? specificFailureMessage(code) : 0;
        if (specific != 0) {
            view.jobStatus.setText(specific);
        } else {
            view.jobStatus.setText(status == R.string.job_failed
                    ? context.getString(status, error == null ? "unknown" : error) : context.getString(status));
        }
        int readingTotal = data.getInt("reading_total", 0);
        if (multiple && job.getState() == WorkInfo.State.RUNNING && "reading_playlist".equals(stage) && readingTotal > 0) {
            int readingPosition = data.getInt("reading_position", 0);
            view.jobStatus.setText(name == null || name.isBlank()
                    ? context.getString(R.string.job_reading_counted, readingPosition, readingTotal)
                    : context.getString(R.string.job_reading_named, readingPosition, readingTotal, name));
        }
        int total = data.getInt("total", 0);
        int completed = data.getInt("completed", 0);
        String detail = context.getString(R.string.job_counts, completed, total,
                data.getInt("downloaded", 0), data.getInt("reused", 0), data.getInt("failed", 0));
        String title = data.getString("title");
        detail += "\n" + context.getString(R.string.job_parallel_limit, data.getInt("parallel_limit", 1));
        if (job.getState() == WorkInfo.State.RUNNING && title != null && !title.isBlank()) {
            detail += "\n" + context.getString(R.string.job_current, title, data.getInt("attempt", 0));
        }
        if (multiple && data.getInt("playlists_failed", 0) > 0) {
            int failedPlaylists = data.getInt("playlists_failed", 0);
            detail += "\n" + context.getResources().getQuantityString(
                    R.plurals.sync_playlists_failed, failedPlaylists, failedPlaylists);
        }
        if (!multiple && job.getState() == WorkInfo.State.SUCCEEDED && !data.getBoolean("count_verified", false)) {
            int expected = data.getInt("expected_count", -1);
            detail += "\n" + (expected > total
                    ? context.getString(R.string.job_source_limited, total, expected)
                    : context.getString(R.string.job_unverified));
        }
        view.jobDetail.setText(detail);
        view.jobProgress.setIndeterminate(total == 0 && !job.getState().isFinished());
        view.jobProgress.setProgress(total == 0 ? 0
                : Math.min(100, (completed * 100 + data.getInt("percent", 0)) / total));
        boolean retry = ImportJobs.canRetry(job);
        boolean failedOnly = ImportJobs.hasImportedTracks(job);
        view.jobAction.setVisibility(!job.getState().isFinished() || retry ? View.VISIBLE : View.GONE);
        view.jobAction.setText(job.getState().isFinished()
                ? failedOnly ? R.string.retry_failed : R.string.retry_import : R.string.cancel);
        view.jobAction.setOnClickListener(ignored -> {
            if (job.getState().isFinished()) actions.retry(job); else actions.cancel(job);
        });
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
    private static int specificFailureMessage(ImportFailure.Code code) {
        return switch (code) {
            case SOURCE_FORMAT_CHANGED -> R.string.job_format_changed;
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
