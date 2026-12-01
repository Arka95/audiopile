package com.audiopile.app.importing;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Dispatches typed requests to injected importers; contains no Android or concrete-provider wiring. */
public final class PlaylistImporterRegistry implements PlaylistImport {
    private static final Pattern URL = Pattern.compile("https://[^\\s<>\"']+", Pattern.CASE_INSENSITIVE);
    private final Map<PlaylistType, PlaylistImporter> importers;

    public PlaylistImporterRegistry(List<PlaylistImporter> importers) {
        Map<PlaylistType, PlaylistImporter> registered = new EnumMap<>(PlaylistType.class);
        for (PlaylistImporter importer : importers) {
            if (registered.putIfAbsent(importer.type(), importer) != null) {
                throw new IllegalArgumentException("A playlist type has multiple importers.");
            }
        }
        this.importers = Map.copyOf(registered);
    }

    @Override public Playlist canonical(Playlist playlist) {
        return importer(playlist.type()).canonical(playlist);
    }

    /** Parse and normalize supported playlists in encounter order without performing extraction.
     * Recognized types without registered adapters remain explicitly unsupported.
     */
    public List<Playlist> fromText(Iterable<? extends CharSequence> texts) {
        Set<Playlist> result = new LinkedHashSet<>();
        for (CharSequence text : texts) {
            if (text == null) continue;
            Matcher urls = URL.matcher(text);
            while (urls.find()) {
                try {
                    result.add(canonical(new Playlist(urls.group().replaceAll("[).,;!]+$", ""))));
                } catch (IllegalArgumentException ignored) {
                    // Explanatory share text can contain unrelated or unsupported links.
                }
            }
        }
        return new ArrayList<>(result);
    }

    @Override public RemotePlaylist importPlaylist(
            Playlist playlist, SongRetryHandler.Cancellation cancellation) throws Exception {
        return importer(playlist.type()).importPlaylist(playlist, cancellation);
    }

    private PlaylistImporter importer(PlaylistType type) {
        PlaylistImporter importer = importers.get(type);
        if (importer == null) throw new IllegalArgumentException("No playlist importer is registered for " + type + ".");
        return importer;
    }
}
