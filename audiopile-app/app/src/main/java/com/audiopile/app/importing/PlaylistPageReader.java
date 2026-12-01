package com.audiopile.app.importing;

/** Injectable page transport; importers and parsers do not own HTTP connection mechanics. */
@FunctionalInterface
public interface PlaylistPageReader {
    String read(String url, SongRetryHandler.Cancellation cancellation) throws Exception;
}
