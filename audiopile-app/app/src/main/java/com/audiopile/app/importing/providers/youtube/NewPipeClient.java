package com.audiopile.app.importing.providers.youtube;

import com.audiopile.app.importing.AudioCandidate;
import com.audiopile.app.importing.ImportFailure;
import com.audiopile.app.importing.Playlist;
import com.audiopile.app.importing.RemotePlaylist;
import com.audiopile.app.importing.SongRetryHandler;
import com.audiopile.app.importing.audio.AudioFormat;
import com.audiopile.app.importing.audio.NewPipeDownloader;

import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.playlist.PlaylistInfo;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.AudioTrackType;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Adapts the pinned Java NewPipe SDK to typed metadata/search/stream ports without native runtimes. */
public final class NewPipeClient implements NewPipeDownloader.Extractor {
    private static boolean initialized;

    private static synchronized void initialize() {
        if (!initialized) {
            NewPipe.init(new NewPipeHttpDownloader());
            initialized = true;
        }
    }

    /** Follow native playlist pages until completion, cancellation or an unavailable continuation.
     * Already exposed songs survive continuation failures, retaining the original source count.
     */
    @Override public RemotePlaylist playlist(Playlist source, SongRetryHandler.Cancellation stop) throws Exception {
        stop.check();
        initialize();
        PlaylistInfo info = PlaylistInfo.getInfo(ServiceList.YouTube, source.url());
        if (!YouTubeLinks.canonical(info.getUrl()).equals(source.url())) {
            throw ImportFailure.sourceUnavailable("The YouTube playlist identity does not match.");
        }
        List<StreamInfoItem> items = new ArrayList<>(info.getRelatedItems());
        requireReadableTracks(info.getStreamCount(), items, info.getErrors());
        Page next = info.getNextPage();
        boolean complete = info.getErrors().isEmpty();
        Set<String> seen = new HashSet<>();
        while (Page.isValid(next)) {
            stop.check();
            String key = next.getUrl() + "\n" + next.getId() + "\n" + next.getIds()
                    + "\n" + Arrays.toString(next.getBody());
            if (!seen.add(key)) { complete = false; break; }
            try {
                var page = PlaylistInfo.getMoreItems(ServiceList.YouTube, source.url(), next);
                requireReadableTracks(info.getStreamCount() - items.size(), page.getItems(), page.getErrors());
                items.addAll(page.getItems());
                next = page.getNextPage();
                if (!page.getErrors().isEmpty()) complete = false;
            } catch (Exception unavailable) {
                stop.check();
                if (unavailable instanceof ImportFailure failure
                        && failure.code() == ImportFailure.Code.SOURCE_FORMAT_CHANGED) throw failure;
                if (isPlaylistParserFailure(unavailable)) throw unavailable;
                complete = false;
                break;
            }
        }
        stop.check();
        RemotePlaylist result = NewPipePlaylistMetadata.adapt(
                source, info.getName(), info.getStreamCount(), items, complete);
        return new RemotePlaylist(result.source(), result.name(), result.tracks(), result.countVerified(),
                result.expectedCount(), NewPipePlaylistMetadata.thumbnail(info.getThumbnails()));
    }

    /** Identify structural parser failures while preserving access, transport and cancellation errors.
     * NewPipe models unavailable content as a ParsingException subclass, so it must be excluded.
     */
    public static boolean isPlaylistParserFailure(Throwable error) {
        boolean parsing = false;
        for (int depth = 0; error != null && depth < 32; depth++, error = error.getCause()) {
            if (error instanceof ContentNotAvailableException || error instanceof ReCaptchaException
                    || error instanceof IOException || error instanceof InterruptedException) return false;
            ImportFailure.Code classified = ImportFailure.classify(error).code();
            if (classified == ImportFailure.Code.AUTH_REQUIRED || classified == ImportFailure.Code.ACCESS_DENIED
                    || classified == ImportFailure.Code.RATE_LIMITED || classified == ImportFailure.Code.TRANSIENT) {
                return false;
            }
            if (error instanceof ParsingException) parsing = true;
        }
        return parsing;
    }

    static void requireReadableTracks(long remaining, List<StreamInfoItem> items, List<Throwable> errors)
            throws ImportFailure {
        if (remaining > 0 && items.isEmpty() && errors.stream().anyMatch(NewPipeClient::isPlaylistParserFailure)) {
            throw ImportFailure.sourceFormatChanged("The YouTube playlist tracks could not be parsed.");
        }
    }

    /** Extract a bounded candidate list for the shared recording matcher, leaving retries to the workflow.
     * Search results carry canonical watch URLs and source attribution rather than media/CDN URLs.
     */
    @Override public List<AudioCandidate> search(String query, SongRetryHandler.Cancellation stop) throws Exception {
        stop.check();
        initialize();
        var handler = ServiceList.YouTube.getSearchQHFactory().fromQuery(query, List.of("videos"), "");
        SearchInfo info = SearchInfo.getInfo(ServiceList.YouTube, handler);
        List<AudioCandidate> result = new ArrayList<>();
        for (var item : info.getRelatedItems()) {
            stop.check();
            if (item instanceof StreamInfoItem stream) {
                try {
                    result.add(new AudioCandidate(YouTubeLinks.canonicalVideo(stream.getUrl()),
                            stream.getName(), stream.getUploaderName(), stream.getDuration(), ""));
                } catch (IllegalArgumentException ignored) {
                    // Non-video search rows cannot be download candidates.
                }
                if (result.size() == 5) break;
            }
        }
        return result;
    }

    /** Return directly downloadable audio-only streams with their offered container and bitrate.
     * Manifest-only and segmented streams are excluded because they require a separate remux stage.
     */
    @Override public List<AudioFormat.Stream> streams(String url, SongRetryHandler.Cancellation stop) throws Exception {
        stop.check();
        initialize();
        StreamInfo info = StreamInfo.getInfo(ServiceList.YouTube, url);
        List<AudioFormat.Stream> result = new ArrayList<>();
        for (AudioStream stream : info.getAudioStreams()) {
            if (stream.getAudioTrackType() != null && stream.getAudioTrackType() != AudioTrackType.ORIGINAL) continue;
            if (!stream.isUrl() || stream.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP) continue;
            AudioFormat format = stream.getFormat() == MediaFormat.M4A ? AudioFormat.M4A
                    : stream.getFormat() == MediaFormat.WEBMA || stream.getFormat() == MediaFormat.WEBMA_OPUS
                    ? AudioFormat.WEBM : null;
            if (format != null) {
                result.add(new AudioFormat.Stream(stream.getContent(), format, stream.getAverageBitrate()));
            }
        }
        stop.check();
        return result;
    }
}
