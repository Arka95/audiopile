package com.audiopile.app.playback;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Remembers the temporary media link of each online song. Links expire and belong to one network, so the player
 * can ask for a song's link to be forgotten and looked up again.
 */
public final class StreamLinks {
    private static final int REMEMBERED = 20;

    /** Finds the media link of a song's watch URL; replaced in tests so they need no network. */
    public interface ILookup {
        String find(String songUrl) throws Exception;
    }

    private final ILookup lookup;
    private final Map<String, String> links = new LinkedHashMap<>();

    public StreamLinks(ILookup lookup) {
        this.lookup = lookup;
    }

    /** Returns the remembered link of a song, or looks it up. The lookup runs on the calling thread and is not
     * locked, so songs never wait for each other. The oldest link is dropped once 20 are remembered.
     */
    public String link(String songUrl) throws Exception {
        synchronized (links) {
            String known = links.get(songUrl);
            if (known != null) return known;
        }
        String found = lookup.find(songUrl);
        synchronized (links) {
            links.put(songUrl, found);
            if (links.size() > REMEMBERED) links.remove(links.keySet().iterator().next());
        }
        return found;
    }

    /** Forgets a link the server refused, unless another request already replaced it. */
    public void forget(String songUrl, String refused) {
        synchronized (links) {
            links.remove(songUrl, refused);
        }
    }
}
