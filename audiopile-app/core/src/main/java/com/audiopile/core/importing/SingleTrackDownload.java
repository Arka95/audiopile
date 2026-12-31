package com.audiopile.core.importing;

import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.model.ProviderTrack;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.function.IntConsumer;
/**
 * Downloads the Audio of one Track into a folder the caller owns, with the same retry rules as a playlist import.
 *
 * <p>Playlist imports download many Tracks and publish them to the library; a host feature that needs just one
 * Audio file (for example a recommended song) uses this class instead. It opens one downloader, runs it under
 * {@link DownloadRetryHandler} (three attempts; backoff for transient errors, a new stream link and then another
 * source after HTTP 403, a fresh download for invalid Audio, another search when no match or sign-in is demanded)
 * and copies the finished file out of the downloader's work folder before the downloader is closed.
 */
public final class SingleTrackDownload {
    private final IAudioDownloaderFactory downloaders;
    private final ICancellation cancellation;
    private final DownloadRetryHandler retry;

    /** Uses the production retry handler, which sleeps between backoff attempts. */
    public SingleTrackDownload(IAudioDownloaderFactory downloaders, ICancellation cancellation) {
        this(downloaders, cancellation, new DownloadRetryHandler());
    }

    /** Test seam: same as the public constructor but with a retry handler whose sleeping can be replaced. */
    SingleTrackDownload(IAudioDownloaderFactory downloaders, ICancellation cancellation, DownloadRetryHandler retry) {
        this.downloaders = downloaders;
        this.cancellation = cancellation;
        this.retry = retry;
    }

    /**
     * Downloads the Audio for {@code track} and returns a copy inside {@code directory}, named like the downloaded file.
     * The source is {@code sourceUrl} when it is not blank, otherwise it is searched from the Track data. The copy
     * replaces an existing file of the same name. A failed download after the retry budget throws the classified
     * {@link ImportFailure}; cancellation throws {@link InterruptedException} and is never retried. Blocks the
     * calling thread; {@code percent} (0-100) is reported from it.
     */
    public File download(ProviderTrack track, String sourceUrl, File directory, IntConsumer percent) throws Exception {
        return downloadWithSource(track, sourceUrl, directory, percent).file();
    }

    /** A finished download and the address it came from, which can differ from the requested one after a retry. */
    public record Download(File file, String sourceUrl) {}

    /** Same as {@link #download} and also returns the source that was used, so a caller can record it in the library. */
    public Download downloadWithSource(ProviderTrack track, String sourceUrl, File directory, IntConsumer percent)
            throws Exception {
        AudioSourceRecovery source = new AudioSourceRecovery(sourceUrl);
        try (IAudioDownloader downloader = downloaders.open(track, percent)) {
            DownloadRetryHandler.Outcome<File> outcome = retry.run(0,
                    () -> fetch(downloader, track, source, directory), attempt -> {},
                    (strategy, failure) -> source.recover(strategy, failure, track, downloader), cancellation);
            if (outcome.failure() != null) throw outcome.failure();
            return new Download(outcome.value(), source.url());
        }
    }

    /**
     * One attempt: resolve the source URL (searching when none is known), download, then copy the downloader-owned file
     * into {@code directory} so it survives the downloader being closed.
     */
    private File fetch(IAudioDownloader downloader, ProviderTrack track, AudioSourceRecovery source, File directory)
            throws Exception {
        String url = source.resolve((variant, excluded) -> downloader.search(track, variant, excluded));
        File staged = downloader.download(track, url, source.fresh());
        cancellation.check();
        return copy(staged, directory);
    }

    /** Copies {@code staged} into {@code directory} (created when missing), replacing a same-named file. */
    private static File copy(File staged, File directory) throws IOException {
        Files.createDirectories(directory.toPath());
        File complete = new File(directory, staged.getName());
        Files.copy(staged.toPath(), complete.toPath(), StandardCopyOption.REPLACE_EXISTING);
        return complete;
    }
}
