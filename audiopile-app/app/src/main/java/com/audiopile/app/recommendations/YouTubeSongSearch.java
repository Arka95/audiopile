package com.audiopile.app.recommendations;

import com.audiopile.core.downloader.NewPipeClient;
import com.audiopile.core.importing.AudioMatcher;

import java.util.List;

/** Finds songs on YouTube for words the user typed, with the version rules that playlist downloads use. */
public final class YouTubeSongSearch {
    private static final int SHOWN = 5;
    private static final int READ = 20;
    private final NewPipeClient client = new NewPipeClient();

    /** Returns the five best matches with cleaned titles. More results are read than shown, so that remixes,
     * covers and very long uploads can give way to the songs listed after them.
     */
    public List<OnlineTrack> songs(String text) throws Exception {
        var found = client.search(AudioMatcher.typedQuery(text), READ, () -> {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        });
        return AudioMatcher.songsFirst(text, found, SHOWN).stream()
                .map(result -> OnlineRecommender.asSong(new OnlineTrack(
                        result.url(), result.title(), result.channel(), result.durationSeconds())))
                .toList();
    }
}
