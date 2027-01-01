package com.audiopile.core.downloader;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.providers.youtube.YouTubeLinks;
import com.audiopile.core.model.AudioCandidate;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.schabi.newpipe.extractor.InfoItem;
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
/**
 * Adapts the pinned Java NewPipe SDK to the typed playlist, search and stream ports of the YouTube downloader.
 * Responsible for one-time SDK initialization, paging through playlist continuations, mapping results into model
 * types, and classifying parser failures; it needs no native runtime and honors the job's cancellation between calls.
 */
public final class NewPipeClient implements YouTubeAudioDownloader.IExtractor {
    private static boolean initialized;

    /** Initialize the NewPipe SDK with the bounded HTTP transport exactly once per process; synchronized so concurrent jobs share it. */
    static synchronized void initialize() {
        if (!initialized) {
            NewPipe.init(new NewPipeHttpDownloader());
            initialized = true;
        }
    }

    /** Follow native playlist pages until completion, cancellation or an unavailable continuation.
     * Already exposed tracks survive continuation failures, retaining the original source count.
     */
    @Override public ProviderPlaylist playlist(PlaylistLink source, ICancellation stop) throws Exception {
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
        ProviderPlaylist result = NewPipePlaylistMetadata.adapt(
                source, info.getName(), info.getStreamCount(), items, complete);
        return new ProviderPlaylist(result.source(), result.name(), result.tracks(), result.countVerified(),
                result.expectedCount(), NewPipePlaylistMetadata.thumbnail(info.getThumbnails()));
    }

    /** Read one video's page and convert it to the same Track form as a playlist entry; no media is requested. */
    @Override public ProviderTrack audio(String url, ICancellation stop) throws Exception {
        stop.check();
        initialize();
        StreamInfo info = StreamInfo.getInfo(ServiceList.YouTube, url);
        stop.check();
        return NewPipePlaylistMetadata.track(info.getUrl(), info.getName(), info.getUploaderName(),
                1, info.getDuration());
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

    /**
     * Fail with a source-format-changed error when entries are expected but none were read and the errors look like parser
     * failures, so a YouTube layout change is reported instead of silently importing an empty playlist.
     */
    static void requireReadableTracks(long remaining, List<StreamInfoItem> items, List<Throwable> errors)
            throws ImportFailure {
        if (remaining > 0 && items.isEmpty() && errors.stream().anyMatch(NewPipeClient::isPlaylistParserFailure)) {
            throw ImportFailure.sourceFormatChanged("The YouTube playlist tracks could not be parsed.");
        }
    }

    /** Extract a bounded candidate list (at most five videos) for the shared audio matcher, leaving retries to the workflow.
     * Search results carry canonical watch URLs and source attribution rather than media/CDN URLs.
     */
    @Override public List<AudioCandidate> search(String query, ICancellation stop) throws Exception {
        return search(query, 5, stop);
    }

    /** Runs the same search and returns at most {@code limit} results from YouTube's first page, in its order. */
    public List<AudioCandidate> search(String query, int limit, ICancellation stop) throws Exception {
        stop.check();
        initialize();
        var handler = ServiceList.YouTube.getSearchQHFactory().fromQuery(query, List.of("videos"), "");
        SearchInfo info = SearchInfo.getInfo(ServiceList.YouTube, handler);
        return videoCandidates(info.getRelatedItems(), limit, stop);
    }

    /**
     * Reads the videos YouTube lists as related to {@code videoUrl}, in the order YouTube gives them. Rows that are not
     * downloadable watch videos (shorts, channels, playlists) are skipped.
     */
    public List<AudioCandidate> related(String videoUrl, ICancellation stop) throws Exception {
        stop.check();
        initialize();
        List<AudioCandidate> result = videoCandidates(
                StreamInfo.getInfo(ServiceList.YouTube, videoUrl).getRelatedItems(), Integer.MAX_VALUE, stop);
        stop.check();
        return result;
    }

    /**
     * Reads the videos of a YouTube radio mix (a {@code watch?v=...&list=RD...} link) in the order YouTube gives them,
     * skipping rows that are not downloadable watch videos.
     */
    public List<AudioCandidate> mix(String mixUrl, ICancellation stop) throws Exception {
        stop.check();
        initialize();
        List<AudioCandidate> result = videoCandidates(
                PlaylistInfo.getInfo(ServiceList.YouTube, mixUrl).getRelatedItems(), Integer.MAX_VALUE, stop);
        stop.check();
        return result;
    }

    /**
     * Converts the stream rows of a result list into candidates with canonical watch URLs, stopping after {@code limit}
     * and checking cancellation per row. Rows without a canonical watch URL cannot be downloaded and are skipped.
     */
    static List<AudioCandidate> videoCandidates(List<? extends InfoItem> items, int limit, ICancellation stop)
            throws InterruptedException {
        List<AudioCandidate> result = new ArrayList<>();
        if (items == null) return result;
        for (InfoItem item : items) {
            stop.check();
            if (item instanceof StreamInfoItem stream) {
                try {
                    result.add(new AudioCandidate(YouTubeLinks.canonicalVideo(stream.getUrl()),
                            stream.getName(), stream.getUploaderName(), stream.getDuration(), ""));
                } catch (IllegalArgumentException ignored) {
                    // Non-video rows cannot be download candidates.
                }
                if (result.size() == limit) break;
            }
        }
        return result;
    }

    /** Return directly downloadable audio-only streams with their offered container and bitrate, and the video's album.
     * Manifest-only and segmented streams are excluded because they require a separate remux stage.
     */
    @Override public YouTubeAudioDownloader.AudioSource source(String url, ICancellation stop) throws Exception {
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
        return new YouTubeAudioDownloader.AudioSource(result, info.getDescription() == null ? ""
                : YouTubeDescription.album(info.getDescription().content()));
    }
}
