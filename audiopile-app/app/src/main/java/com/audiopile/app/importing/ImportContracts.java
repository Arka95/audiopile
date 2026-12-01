package com.audiopile.app.importing;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogSong;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Immutable input/output contracts for each state in the playlist import workflow. */
public final class ImportContracts {
    private ImportContracts() {}

    public record Request(Playlist playlist, boolean retryOnly) {
        public Request { Objects.requireNonNull(playlist); }
    }

    public record Prepared(CatalogPlaylist playlist, List<CatalogSong> songs) {
        public Prepared {
            Objects.requireNonNull(playlist);
            songs = List.copyOf(songs);
            if (songs.stream().anyMatch(song -> !song.playlistUrl().equals(playlist.url()))) {
                throw new IllegalArgumentException("Prepared songs must belong to the imported playlist.");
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
            if (summary.total() != prepared.songs().size() || summary.completed() != summary.total()) {
                throw new IllegalArgumentException("A completed download result must account for every occurrence.");
            }
        }
    }

    public record PublicationRequest(Optional<CatalogPlaylist> playlist, Map<String, CatalogSong> committedSongs) {
        public PublicationRequest {
            Objects.requireNonNull(playlist);
            committedSongs = Map.copyOf(committedSongs);
            if (!committedSongs.isEmpty() && (playlist.isEmpty() || committedSongs.values().stream()
                    .anyMatch(song -> !song.playlistUrl().equals(playlist.get().url())))) {
                throw new IllegalArgumentException("Committed songs must belong to the publication playlist.");
            }
        }
    }

    public record Published(Optional<CatalogPlaylist> playlist, int newlyPublished) {
        public Published {
            Objects.requireNonNull(playlist);
            if (newlyPublished < 0 || (playlist.isEmpty() && newlyPublished != 0)) {
                throw new IllegalArgumentException("The publication result is inconsistent.");
            }
        }
    }
}
