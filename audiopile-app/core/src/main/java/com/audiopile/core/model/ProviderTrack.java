package com.audiopile.core.model;

/**
 * Canonical Audiopile track metadata, independent of provider, persistence and download adapters.
 *
 * <p>Null text fields are normalised to empty text so callers never null-check. Two tracks describe the same Audio
 * by {@link #identity()} (ID first, else normalised title and artist) or by {@link #matches}.
 *
 * @param trackId provider-namespaced track ID, empty when the provider gave none
 * @param title track title
 * @param artist artist name
 * @param album album name
 * @param position position in its playlist, used only for ordering
 * @param durationSeconds length in seconds, or a negative value when unknown
 * @param trackUrl provider page of the track, empty when unknown
 * @param coverArtUrl track picture address, empty when none
 * @param playlistCoverArtUrl playlist picture address used when the track has none of its own
 * @param albumArtist artist of the whole album, empty when the provider gave none
 * @param genre genre name, empty when the provider gave none
 */
public record ProviderTrack(
        String trackId, String title, String artist, String album,
        int position, long durationSeconds, String trackUrl,
        String coverArtUrl, String playlistCoverArtUrl, String albumArtist, String genre) {
    /** Creates a track with no album artist or genre. */
    public ProviderTrack(String trackId, String title, String artist, String album,
            int position, long durationSeconds, String trackUrl, String coverArtUrl, String playlistCoverArtUrl) {
        this(trackId, title, artist, album, position, durationSeconds, trackUrl, coverArtUrl, playlistCoverArtUrl,
                "", "");
    }

    /** Creates a track with no cover art references, album artist or genre. */
    public ProviderTrack(String trackId, String title, String artist, String album,
            int position, long durationSeconds, String trackUrl) {
        this(trackId, title, artist, album, position, durationSeconds, trackUrl, "", "");
    }

    /** Replaces null text fields with empty text. */
    public ProviderTrack {
        trackId = trackId == null ? "" : trackId;
        title = title == null ? "" : title;
        artist = artist == null ? "" : artist;
        album = album == null ? "" : album;
        trackUrl = trackUrl == null ? "" : trackUrl;
        coverArtUrl = coverArtUrl == null ? "" : coverArtUrl;
        playlistCoverArtUrl = playlistCoverArtUrl == null ? "" : playlistCoverArtUrl;
        albumArtist = albumArtist == null ? "" : albumArtist;
        genre = genre == null ? "" : genre;
    }

    /**
     * Returns a copy with the given cover art references and the same identity, position and attribution.
     * The track's own picture and the playlist fallback stay separate until the picture is actually fetched.
     */
    public ProviderTrack withCoverArt(String coverArt, String fallback) {
        return new ProviderTrack(trackId, title, artist, album, position, durationSeconds,
                trackUrl, coverArt, fallback, albumArtist, genre);
    }

    /** Returns a copy with the given album, album artist and genre; everything else stays the same. */
    public ProviderTrack withDetails(String newAlbum, String newAlbumArtist, String newGenre) {
        return new ProviderTrack(trackId, title, artist, newAlbum, position, durationSeconds,
                trackUrl, coverArtUrl, playlistCoverArtUrl, newAlbumArtist, newGenre);
    }

    /** Returns a copy with another position in the playlist; everything else stays the same. */
    public ProviderTrack withPosition(int newPosition) {
        return new ProviderTrack(trackId, title, artist, album, newPosition, durationSeconds,
                trackUrl, coverArtUrl, playlistCoverArtUrl, albumArtist, genre);
    }

    /** Returns a copy whose blank cover art references, album artist and genre are taken from {@code known}. */
    public ProviderTrack withMissingFrom(ProviderTrack known) {
        return withCoverArt(coverArtUrl.isBlank() ? known.coverArtUrl : coverArtUrl,
                playlistCoverArtUrl.isBlank() ? known.playlistCoverArtUrl : playlistCoverArtUrl)
                .withDetails(album, albumArtist.isBlank() ? known.albumArtist : albumArtist,
                        genre.isBlank() ? known.genre : genre);
    }

    /**
     * Returns the key that decides whether two tracks describe the same Audio in saved library files: the lowercase ID
     * prefixed {@code id:} when there is one (provider namespaces keep non-Amazon IDs distinct), otherwise the
     * normalised title and artist prefixed {@code title:}.
     */
    public String identity() {
        return trackId.isBlank()
                ? "title:" + StableIds.normalized(title) + "\n" + StableIds.normalized(artist)
                : "id:" + trackId.strip().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * Tells whether this track satisfies a request. A request with an ID matches only a track with the same ID
     * (case-insensitive); a request without one matches by normalised title and artist, and needs a title so an
     * empty request cannot match everything.
     */
    public boolean matches(ProviderTrack requested) {
        return requested.trackId().isBlank()
                ? !requested.title().isBlank()
                    && StableIds.normalized(title).equals(StableIds.normalized(requested.title()))
                    && StableIds.normalized(artist).equals(StableIds.normalized(requested.artist()))
                : !trackId.isBlank() && trackId.strip().equalsIgnoreCase(requested.trackId().strip());
    }
}
