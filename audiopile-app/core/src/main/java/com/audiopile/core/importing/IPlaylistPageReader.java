package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;
/** Injectable page transport; importers and parsers do not own HTTP connection mechanics. */
@FunctionalInterface
public interface IPlaylistPageReader {
    String read(String url, ICancellation cancellation) throws Exception;
}
