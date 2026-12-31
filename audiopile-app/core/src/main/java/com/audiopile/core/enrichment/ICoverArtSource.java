package com.audiopile.core.enrichment;

/** Fetches a picture and returns it ready to embed. */
@FunctionalInterface
public interface ICoverArtSource {
    /** Returns the JPEG bytes, or null when the picture is unavailable. */
    byte[] load(String url) throws InterruptedException;
}
