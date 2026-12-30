package com.audiopile.core.importing;

import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
/** Immutable input/output contracts for each state in the playlist import workflow. */
public final class ImportStages {
    private ImportStages() {}

    public record Request(PlaylistLink playlist, boolean retryOnly) {
        public Request { Objects.requireNonNull(playlist); }
    }

    public record Prepared(StoredPlaylist playlist, List<StoredTrack> tracks) {
        public Prepared {
            Objects.requireNonNull(playlist);
            tracks = List.copyOf(tracks);
            if (tracks.stream().anyMatch(track -> !track.playlistUrl().equals(playlist.url()))) {
                throw new IllegalArgumentException("Prepared tracks must belong to the imported playlist.");
            }
        }
    }

    public record DownloadSummary(int total, int completed, int downloaded, int reused, int failed) {
        public DownloadSummary {
            if (total < 0 || completed < 0 || downloaded < 0 || reused < 0 || failed < 0
                    || completed > total || downloaded + reused + failed != completed) {
                throw new IllegalArgumentException("The download summary is inconsistent.");
            }
        }
    }

    public record Downloaded(Prepared prepared, DownloadSummary summary) {
        public Downloaded {
            Objects.requireNonNull(prepared);
            Objects.requireNonNull(summary);
            if (summary.total() != prepared.tracks().size() || summary.completed() != summary.total()) {
                throw new IllegalArgumentException("A completed download result must account for every occurrence.");
            }
        }
    }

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

    public record Published(Optional<StoredPlaylist> playlist, int newlyPublished) {
        public Published {
            Objects.requireNonNull(playlist);
            if (newlyPublished < 0 || (playlist.isEmpty() && newlyPublished != 0)) {
                throw new IllegalArgumentException("The publication result is inconsistent.");
            }
        }
    }
}
