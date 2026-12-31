package com.audiopile.core.importing.providers.apple;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.IPlaylistPageReader;
import com.audiopile.core.importing.ProviderPlaylistImporter;
import com.audiopile.core.model.LinkType;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.util.ArrayList;
import java.util.List;
/**
 * Provider importer for public Apple Music playlists in the shared action chain.
 * It recognizes playlist links through {@link AppleMusicLinks}, downloads the public playlist page
 * with the injected reader and passes it to {@link ApplePlaylistMetadata}. It returns the Track
 * entries (title, artists, album, duration, CoverArt URL) as a {@link ProviderPlaylist}. The public iTunes
 * lookup, read with {@link AppleAudioMetadata}, adds their genres and album artists and describes links to one audio.
 */
public final class AppleMusicPlaylistImporter extends ProviderPlaylistImporter {
    /** Songs asked for in one lookup; the service leaves some out of its answer beyond about 200. */
    private static final int LOOKUP_SIZE = 150;
    private final IPlaylistPageReader pages;

    /**
     * Creates the importer for {@link Provider#APPLE}.
     * The reader fetches the playlist page HTML.
     */
    public AppleMusicPlaylistImporter(IPlaylistPageReader pages) {
        super(Provider.APPLE);
        this.pages = pages;
    }

    @Override protected String canonicalUrl(String url) {
        return AppleMusicLinks.canonical(url);
    }

    @Override protected LinkType linkType(String url) {
        return AppleMusicLinks.audio(url).isEmpty() ? LinkType.PLAYLIST : LinkType.AUDIO;
    }

    @Override protected String canonicalAudioUrl(String url) {
        return AppleMusicLinks.audio(url);
    }

    /** Looks the audio up by its id in the store of the link's country. */
    @Override protected ProviderTrack extractAudio(String url, ICancellation cancellation) throws Exception {
        return AppleAudioMetadata.parse(url, pages.read(AppleMusicLinks.lookup(url), cancellation));
    }

    /**
     * Fetches the playlist page, honours cancellation, parses its embedded server data and adds the song details.
     * Parsing raises an {@code ImportFailure} when the playlist data is absent or malformed.
     */
    @Override protected ProviderPlaylist extract(
            PlaylistLink playlist, ICancellation cancellation) throws Exception {
        String html = pages.read(playlist.url(), cancellation);
        cancellation.check();
        ProviderPlaylist parsed = ApplePlaylistMetadata.parse(playlist.url(), html);
        return new ProviderPlaylist(parsed.source(), parsed.name(),
                withDetails(playlist.url(), parsed.tracks(), cancellation),
                parsed.countVerified(), parsed.expectedCount(), parsed.coverArtUrl());
    }

    /**
     * Looks the songs up in batches and adds their genre and album artist. These are optional, so when a lookup
     * fails the remaining songs are returned as the playlist page described them.
     */
    private List<ProviderTrack> withDetails(String url, List<ProviderTrack> tracks, ICancellation cancellation)
            throws InterruptedException {
        List<ProviderTrack> detailed = new ArrayList<>();
        for (int start = 0; start < tracks.size(); start += LOOKUP_SIZE) {
            List<ProviderTrack> batch = tracks.subList(start, Math.min(tracks.size(), start + LOOKUP_SIZE));
            List<String> ids = batch.stream().map(ProviderTrack::trackId).filter(id -> id.matches("apple:\\d+"))
                    .map(id -> id.substring("apple:".length())).distinct().toList();
            cancellation.check();
            try {
                detailed.addAll(ids.isEmpty() ? batch : AppleAudioMetadata.addDetails(
                        batch, pages.read(AppleMusicLinks.lookup(url, ids), cancellation)));
            } catch (InterruptedException cancelled) {
                throw cancelled;
            } catch (Exception unavailable) {
                cancellation.check();
                detailed.addAll(tracks.subList(start, tracks.size()));
                break;
            }
        }
        return detailed;
    }
}
