package com.audiopile.core.importing;

import com.audiopile.core.interfaces.Cancellation;
/** Injectable page transport; importers and parsers do not own HTTP connection mechanics. */
@FunctionalInterface
public interface PlaylistPageReader {
    String read(String url, Cancellation cancellation) throws Exception;
}
