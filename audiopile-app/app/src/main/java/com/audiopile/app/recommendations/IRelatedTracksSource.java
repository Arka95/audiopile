package com.audiopile.app.recommendations;

import java.util.List;

/** Port for online "related tracks" lookups so ranking and UI stay provider-independent. */
public interface IRelatedTracksSource {
    /** Resolve a seed search query to a track and return its related uploads in provider order. */
    List<OnlineTrack> related(String query) throws Exception;

    /** Return a directly playable audio stream URL for short previews of a suggested track. */
    String previewStream(String trackUrl) throws Exception;
}
