package com.audiopile.app.importing.providers.youtube;

import com.audiopile.app.importing.AudioCandidate;
import com.audiopile.app.importing.audio.AudioFormat;
import com.audiopile.app.recommendations.OnlineSong;
import com.audiopile.app.recommendations.RelatedSongsSource;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.playlist.PlaylistInfo;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** YouTube related-songs source: search a seed, then read its related videos and radio mix via NewPipe. */
public final class YouTubeRelatedSongs implements RelatedSongsSource {
    private static final int MIN_RELATED = 10;
    private final NewPipeClient client = new NewPipeClient();

    /** Resolve the first search match for the seed, then collect related items plus its "RD" radio mix.
     * Raw upload titles/channels are returned; the recommender cleans and filters them.
     */
    @Override public List<OnlineSong> related(String query) throws Exception {
        List<AudioCandidate> matches = client.search(query, () -> {});
        if (matches.isEmpty()) return List.of();
        String seedUrl = matches.get(0).url();
        NewPipeClient.initialize();
        List<OnlineSong> result = new ArrayList<>();
        add(result, StreamInfo.getInfo(ServiceList.YouTube, seedUrl).getRelatedItems());
        if (result.size() < MIN_RELATED) {
            String id = seedUrl.substring(seedUrl.length() - 11);
            try {
                add(result, PlaylistInfo.getInfo(ServiceList.YouTube,
                        "https://www.youtube.com/watch?v=" + id + "&list=RD" + id).getRelatedItems());
            } catch (Exception ignored) {
                // Radio mixes are optional; related videos already cover the seed.
            }
        }
        return result;
    }

    /** Pick the highest-bitrate progressive M4A stream, falling back to WebM audio. */
    @Override public String previewStream(String songUrl) throws Exception {
        return client.streams(songUrl, () -> {}).stream()
                .max(Comparator.comparing((AudioFormat.Stream stream) -> stream.format() == AudioFormat.M4A)
                        .thenComparingInt(AudioFormat.Stream::bitrateKbps))
                .map(AudioFormat.Stream::url)
                .orElseThrow(() -> new IllegalStateException("No playable audio stream."));
    }

    private static void add(List<OnlineSong> result, List<? extends InfoItem> items) {
        for (InfoItem item : items) {
            if (!(item instanceof StreamInfoItem stream)) continue;
            try {
                result.add(new OnlineSong(YouTubeLinks.canonicalVideo(stream.getUrl()), stream.getName(),
                        stream.getUploaderName(), stream.getDuration()));
            } catch (IllegalArgumentException ignored) {
                // Shorts, channels and other non-watch rows cannot be downloaded.
            }
        }
    }
}
