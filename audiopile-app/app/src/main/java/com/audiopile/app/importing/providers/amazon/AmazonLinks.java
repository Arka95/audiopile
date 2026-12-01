package com.audiopile.app.importing.providers.amazon;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parse one or many Amazon playlist links from share text without accepting arbitrary URLs. */
public final class AmazonLinks {
    private static final Pattern URL = Pattern.compile("https://[^\\s<>\"']+");
    private static final Set<String> HOSTS = Set.of(
            "music.amazon.in", "music.amazon.com", "music.amazon.co.uk", "music.amazon.de",
            "music.amazon.fr", "music.amazon.it", "music.amazon.es", "music.amazon.co.jp",
            "music.amazon.com.au", "music.amazon.ca", "music.amazon.com.br", "music.amazon.com.mx");
    private static final Pattern PLAYLIST = Pattern.compile("/(?:user-playlists|playlists)/[^/]+/?");

    private AmazonLinks() {}

    /** Extract unique links within one share while preserving their encounter order.
     * Separate share intents still enqueue separate durable workflow jobs.
     */
    public static List<String> fromText(Iterable<? extends CharSequence> texts) {
        Set<String> links = new LinkedHashSet<>();
        for (CharSequence text : texts) {
            if (text == null) {
                continue;
            }
            Matcher matcher = URL.matcher(text);
            while (matcher.find()) {
                String value = matcher.group().replaceAll("[).,;!]+$", "");
                try {
                    links.add(canonical(value));
                } catch (IllegalArgumentException ignored) {
                    // A share may contain unrelated explanatory links alongside the playlist.
                }
            }
        }
        return new ArrayList<>(links);
    }

    public static String canonical(String text) {
        try {
            URI uri = new URI(text.strip());
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !HOSTS.contains(host)
                    || uri.getRawUserInfo() != null || uri.getPort() != -1
                    || !PLAYLIST.matcher(uri.getPath()).matches()) {
                throw new IllegalArgumentException("Share a direct public Amazon Music playlist link.");
            }
            return new URI("https", host, uri.getPath().replaceAll("/$", ""), null).toASCIIString();
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("The shared playlist link is invalid.", exception);
        }
    }

    public static boolean isAmazonPage(String text) {
        try {
            URI uri = new URI(text);
            return "https".equalsIgnoreCase(uri.getScheme())
                    && HOSTS.contains(String.valueOf(uri.getHost()).toLowerCase(Locale.ROOT));
        } catch (URISyntaxException exception) {
            return false;
        }
    }
}
