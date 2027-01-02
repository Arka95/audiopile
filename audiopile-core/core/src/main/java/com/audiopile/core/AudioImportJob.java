package com.audiopile.core;

import com.audiopile.core.downloader.WorkFolders;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.importing.SingleTrackDownload;
import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.model.ExistingAudio;
import com.audiopile.core.model.LinkType;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.SharedLink;
import com.audiopile.core.model.StableIds;
import com.audiopile.core.store.InvalidStoreException;
import java.io.File;
import java.io.IOException;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Imports one shared audio link into a library: reads the audio's data from its provider, reuses the audio when the
 * library already has it (adding a missing CoverArt), and otherwise downloads, tags and saves it.
 *
 * <p>It uses the same wiring as {@link PlaylistImportJob}, so providers, download retries and the check for existing
 * audio behave as in a playlist import. The audio belongs to no playlist, so nothing is written to the Store; the host
 * decides what to do with the returned path. Callers hold the library configuration lock.
 */
public final class AudioImportJob {
    /** The imported audio: its data, its path in the library, and whether it was there before this job. */
    public record Result(ProviderTrack track, String path, boolean reused) {}

    private final RunWiring.IFactory wiring;
    private final File workDirectory;

    /** Keeps the host services and options; no work happens until {@link #run}. */
    public AudioImportJob(PlaylistImportJob.Host host, PlaylistImportJob.Options options) {
        this(new PlaylistImportJob(host, options)::open, host.workDirectory());
    }

    /** Test seam: supplies the run wiring and the folder that receives the finished download. */
    AudioImportJob(RunWiring.IFactory wiring, File workDirectory) {
        this.wiring = wiring;
        this.workDirectory = workDirectory;
    }

    /**
     * Runs the import for {@code url}, which must be an audio link.
     *
     * @param found receives the audio's data as soon as it is read, before any download
     * @param percent receives the download progress, 0 to 100
     * @throws ImportFailure when the link cannot be read or the download fails after its retries
     */
    public Result run(String url, ICancellation cancellation, Consumer<ProviderTrack> found, IntConsumer percent,
            ImportMetrics metrics) throws Exception {
        try (RunWiring run = wiring.open(cancellation, metrics)) {
            SharedLink link = run.importer().classify(url);
            if (link.type() != LinkType.AUDIO) {
                throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1, "The link is not one audio.");
            }
            ProviderTrack track = metrics.measure("audio_read", () -> run.importer().importAudio(link, cancellation));
            found.accept(track);
            ExistingAudio existing = run.library().existing(track);
            if (existing != null) {
                addMissingCoverArt(run, existing, track, cancellation, metrics);
                return new Result(track, existing.path(), true);
            }
            return new Result(track, download(run, track, cancellation, percent, metrics), false);
        } catch (InvalidStoreException invalid) {
            throw PlaylistImportJob.invalidStoreFailure();
        }
    }

    /**
     * Adds the provider's CoverArt to reused audio that has none, when the audio settings ask for CoverArt. A failure
     * leaves the audio as it was and does not fail the job; cancellation is passed on.
     */
    private static void addMissingCoverArt(RunWiring run, ExistingAudio existing, ProviderTrack track,
            ICancellation cancellation, ImportMetrics metrics) throws InterruptedException {
        try (IAudioDownloader downloader = run.downloaders().open(track, percent -> {})) {
            if (!downloader.coverArtEnabled()) return;
            metrics.measure("cover_art_enrich", () -> {
                run.library().enrichCoverArt(existing, track, downloader, cancellation);
                return null;
            });
        } catch (InterruptedException cancelled) {
            throw cancelled;
        } catch (Exception unavailable) {
            cancellation.check();
        }
    }

    /**
     * Downloads the audio into its own work folder and saves it in the library. The folder is always deleted, and its
     * name follows {@link WorkFolders}, so one left by an ended process is removed by a later job.
     */
    private String download(RunWiring run, ProviderTrack track, ICancellation cancellation, IntConsumer percent,
            ImportMetrics metrics) throws Exception {
        File staging = new File(workDirectory, "audiopile-" + StableIds.hash(metrics.runId()).substring(0, 16)
                + "-" + UUID.randomUUID());
        try {
            SingleTrackDownload.Download audio = new SingleTrackDownload(run.downloaders(), cancellation)
                    .downloadWithSource(track, "", staging, percent);
            cancellation.check();
            return run.library().save(audio.file(), track, audio.sourceUrl());
        } finally {
            try {
                WorkFolders.delete(staging);
            } catch (IOException kept) {
                // The audio is already saved or its failure already thrown; a later job removes the folder.
            }
        }
    }
}
