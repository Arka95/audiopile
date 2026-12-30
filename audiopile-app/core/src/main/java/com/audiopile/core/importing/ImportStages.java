package com.audiopile.core.importing;

import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
/**
 * Immutable data passed between the import workflow steps: {@code Request} into the import step,
 * {@code Prepared} into the download step, {@code Downloaded} out of it, then {@code PublicationRequest}
 * into the publish step and {@code Published} as the result. Each record validates its invariants in
 * its constructor (for example that Tracks belong to the playlist and that counters add up), so an
 * inconsistent hand-off fails immediately.
 */
public final class ImportStages {
    private ImportStages() {}

    /** Input to the import step: the playlist to import, and whether to skip the provider and only retry stored Tracks. */
    public record Request(PlaylistLink playlist, boolean retryOnly) {
        public Request { Objects.requireNonNull(playlist); }
    }

    /** Import step output: the stored playlist and its Track occurrences, which must all belong to that playlist. */
    public record Prepared(StoredPlaylist playlist, List<StoredTrack> tracks) {
        public Prepared {
            Objects.requireNonNull(playlist);
            tracks = List.copyOf(tracks);
            if (tracks.stream().anyMatch(track -> !track.playlistUrl().equals(playlist.url()))) {
                throw new IllegalArgumentException("Prepared tracks must belong to the imported playlist.");
            }
        }
    }

    /** Final counters of the download step; completed must equal downloaded + reused + failed and not exceed total. */
    public record DownloadSummary(int total, int completed, int downloaded, int reused, int failed) {
        public DownloadSummary {
            if (total < 0 || completed < 0 || downloaded < 0 || reused < 0 || failed < 0
                    || completed > total || downloaded + reused + failed != completed) {
                throw new IllegalArgumentException("The download summary is inconsistent.");
            }
        }
    }

    /** Download step output: the prepared data plus a summary that accounts for every occurrence. */
    public record Downloaded(Prepared prepared, DownloadSummary summary) {
        public Downloaded {
            Objects.requireNonNull(prepared);
            Objects.requireNonNull(summary);
            if (summary.total() != prepared.tracks().size() || summary.completed() != summary.total()) {
                throw new IllegalArgumentException("A completed download result must account for every occurrence.");
            }
        }
    }

    /** Publish step input: the playlist, if one was prepared, and the Tracks committed during this run keyed by Store key. */
    public record PublicationRequest(Optional<StoredPlaylist> playlist, Map<String, StoredTrack> committedTracks) {
        public PublicationRequest {
            Objects.requireNonNull(playlist);
            committedTracks = Map.copyOf(committedTracks);
            if (!committedTracks.isEmpty() && (playlist.isEmpty() || committedTracks.values().stream()
                    .anyMatch(track -> !track.playlistUrl().equals(playlist.get().url())))) {
                throw new IllegalArgumentException("Committed tracks must belong to the publication playlist.");
            }
        }
    }

    /** Publish step result: the final playlist (absent when none was prepared) and how many Tracks were newly published. */
    public record Published(Optional<StoredPlaylist> playlist, int newlyPublished) {
        public Published {
            Objects.requireNonNull(playlist);
            if (newlyPublished < 0 || (playlist.isEmpty() && newlyPublished != 0)) {
                throw new IllegalArgumentException("The publication result is inconsistent.");
            }
        }
    }
}
