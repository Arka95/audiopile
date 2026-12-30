package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/** Dispatches typed requests to injected importers; contains no Android or concrete-provider wiring. */
public final class PlaylistImporterRegistry implements IPlaylistImporter {
    private static final Pattern URL = Pattern.compile("https://[^\\s<>\"']+", Pattern.CASE_INSENSITIVE);
    private final Map<Provider, ProviderPlaylistImporter> importers;

    public PlaylistImporterRegistry(List<ProviderPlaylistImporter> importers) {
        Map<Provider, ProviderPlaylistImporter> registered = new EnumMap<>(Provider.class);
        for (ProviderPlaylistImporter importer : importers) {
            if (registered.putIfAbsent(importer.type(), importer) != null) {
                throw new IllegalArgumentException("A playlist type has multiple importers.");
            }
        }
        this.importers = Map.copyOf(registered);
    }

    @Override public PlaylistLink canonical(PlaylistLink playlist) {
        return importer(playlist.type()).canonical(playlist);
    }

    /** Parse and normalize supported playlists in encounter order without performing extraction.
     * Recognized types without registered adapters remain explicitly unsupported.
     */
    public List<PlaylistLink> fromText(Iterable<? extends CharSequence> texts) {
        Set<PlaylistLink> result = new LinkedHashSet<>();
        for (CharSequence text : texts) {
            if (text == null) continue;
            Matcher urls = URL.matcher(text);
            while (urls.find()) {
                try {
                    result.add(canonical(new PlaylistLink(urls.group().replaceAll("[).,;!]+$", ""))));
                } catch (IllegalArgumentException ignored) {
                    // Explanatory share text can contain unrelated or unsupported links.
                }
            }
        }
        return new ArrayList<>(result);
    }

    @Override public ProviderPlaylist importPlaylist(
            PlaylistLink playlist, ICancellation cancellation) throws Exception {
        return importer(playlist.type()).importPlaylist(playlist, cancellation);
    }

    private ProviderPlaylistImporter importer(Provider type) {
        ProviderPlaylistImporter importer = importers.get(type);
        if (importer == null) throw new IllegalArgumentException("No playlist importer is registered for " + type + ".");
        return importer;
    }
}
