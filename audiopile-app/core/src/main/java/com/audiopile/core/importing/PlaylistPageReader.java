package com.audiopile.core.importing;
/** Injectable page transport; importers and parsers do not own HTTP connection mechanics. */
@FunctionalInterface
public interface PlaylistPageReader {
    String read(String url, Cancellation cancellation) throws Exception;
}
