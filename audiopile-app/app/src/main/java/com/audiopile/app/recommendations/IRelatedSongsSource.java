package com.audiopile.app.recommendations;

import java.util.List;

/** Port for online "related songs" lookups so ranking and UI stay provider-independent. */
public interface IRelatedSongsSource {
    /** Resolve a seed search query to a recording and return its related uploads in provider order. */
    List<OnlineSong> related(String query) throws Exception;

    /** Return a directly playable audio stream URL for short previews of a suggested recording. */
    String previewStream(String songUrl) throws Exception;
}
