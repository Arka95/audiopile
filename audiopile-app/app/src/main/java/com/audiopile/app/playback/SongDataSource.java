package com.audiopile.app.playback;

import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;
import java.util.Map;

/**
 * Supplies the player with the bytes of one song. Library songs are read from their file; online songs are read
 * from a temporary media link, which is looked up when the song opens and renewed once if the server refuses it.
 */
@OptIn(markerClass = UnstableApi.class)
final class SongDataSource implements DataSource {
    private final DataSource files;
    private final DataSource network;
    private final StreamLinks links;
    private DataSource current;

    SongDataSource(DataSource files, DataSource network, StreamLinks links) {
        this.files = files;
        this.network = network;
        this.links = links;
    }

    /** Opens a library file, or the song's media link at the requested position. A refused link is replaced and
     * tried once more; any other failure is left to the player, which has its own retries.
     */
    @Override public long open(@NonNull DataSpec request) throws IOException {
        String songUrl = PlaybackConnection.onlineUrl(request.uri);
        if (songUrl == null) {
            current = files;
            return files.open(request);
        }
        current = network;
        String link = link(songUrl);
        try {
            return network.open(mediaRequest(request, link));
        } catch (HttpDataSource.InvalidResponseCodeException refused) {
            if (!List.of(403, 404, 410).contains(refused.responseCode)) throw refused;
            network.close();
            links.forget(songUrl, link);
            return network.open(mediaRequest(request, link(songUrl)));
        }
    }

    /** Looks up a media link as an I/O step, without placing the link or the provider's message in the error. */
    private String link(String songUrl) throws IOException {
        try {
            return links.link(songUrl);
        } catch (InterruptedException stopped) {
            throw new InterruptedIOException("The song was closed.");
        } catch (IOException unavailable) {
            throw unavailable;
        } catch (Exception unavailable) {
            throw new IOException("The online song is unavailable.", unavailable);
        }
    }

    /** Points the request at the media link. YouTube slows a request without a byte range to about playback speed,
     * so reading from the start asks for the range explicitly; later positions already send one.
     */
    static DataSpec mediaRequest(DataSpec request, String link) {
        DataSpec media = request.withUri(Uri.parse(link));
        return request.position == 0 && request.length == C.LENGTH_UNSET
                ? media.withAdditionalHeaders(Map.of("Range", "bytes=0-")) : media;
    }

    @Override public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
        return current.read(buffer, offset, length);
    }

    @Nullable @Override public Uri getUri() { return current == null ? null : current.getUri(); }

    @NonNull @Override public Map<String, List<String>> getResponseHeaders() {
        return current == null ? Map.of() : current.getResponseHeaders();
    }

    @Override public void addTransferListener(@NonNull TransferListener listener) {
        files.addTransferListener(listener);
        network.addTransferListener(listener);
    }

    @Override public void close() throws IOException {
        if (current != null) current.close();
        current = null;
    }
}
