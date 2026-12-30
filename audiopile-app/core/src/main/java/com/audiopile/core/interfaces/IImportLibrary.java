package com.audiopile.core.interfaces;

import com.audiopile.core.model.ExistingAudio;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.File;
import java.io.IOException;
import java.util.List;

/** The library side of an import: stores audio, publishes playlists and exports portable metadata. */
public interface IImportLibrary {
    default boolean blacklisted(ProviderTrack track) throws IOException { return false; }

    ExistingAudio existing(ProviderTrack track) throws IOException;

    String save(File file, ProviderTrack track, String youtubeUrl) throws IOException;

    String publish(StoredPlaylist playlist, List<StoredTrack> tracks) throws IOException;

    default String existingPlaylist(StoredPlaylist playlist) throws IOException {
        return playlist.documentUri();
    }

    void exportMetadata(IPlaylistStore store) throws IOException;

    default void enrichCoverArt(ExistingAudio audio, ProviderTrack track, IAudioDownloader downloader,
            ICancellation stop) throws Exception {}
}
