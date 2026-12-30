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
/**
 * {@code IPlaylistImporter} that routes each request to the {@code ProviderPlaylistImporter}
 * registered for the link's provider type, and can extract supported playlist links from free text.
 * It holds no host or concrete-provider wiring: the importers are injected, at most one per provider.
 */
public final class PlaylistImporterRegistry implements IPlaylistImporter {
    private static final Pattern URL = Pattern.compile("https://[^\\s<>\"']+", Pattern.CASE_INSENSITIVE);
    private final Map<Provider, ProviderPlaylistImporter> importers;

    /** Indexes the importers by provider type, rejecting two importers for the same provider. */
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

    /**
     * Parse and normalize supported playlists in encounter order without performing extraction.
     * Finds each https URL in the texts, trims trailing punctuation, canonicalizes it through its
     * provider's importer, drops duplicates and silently skips links that are unrelated or whose
     * provider has no registered importer.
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

    /** Looks up the importer for a provider type, failing with IllegalArgumentException when none is registered. */
    private ProviderPlaylistImporter importer(Provider type) {
        ProviderPlaylistImporter importer = importers.get(type);
        if (importer == null) throw new IllegalArgumentException("No playlist importer is registered for " + type + ".");
        return importer;
    }
}
