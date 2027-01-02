# Audiopile core: developer guide

Internals of the `core` library: package ownership, dependency rules, extension points, saved names and testing.
Product description and usage are in the [core guide](README.md).

Related documents: [project README](../../README.md) | [core guide](README.md) | [library data](library-data.md) |
[Android development](../../audiopile-app/docs/dev.readme.md)

## Modules and setup

| Module | Responsibility | Dependencies |
|---|---|---|
| `core` (`com.audiopile.core`) | Import, download, tagging, Store and library logic | Java standard library only; `org.json` is `compileOnly` (the host supplies it); NewPipeExtractor is an `api` dependency |
| `core-cli` (`com.audiopile.cli`) | Desktop program and reference host adapters (NIO files, JDBC SQLite for the developer databases) | `core`, `org.json`, `sqlite-jdbc` |
| `app` (in `audiopile-app`) | Android application; depends on `core` for playlist import, Store (CSV), library files, tags and models | Android SDK |

Prerequisites: JDK 17 and Gradle 8.9 (no wrapper). The Android SDK is needed only for the app.

`core` and `core-cli` form their own Gradle build in `audiopile-core`; run their tasks from that folder. Another Gradle
build uses core the way the app does: add `includeBuild("<path>/audiopile-core")` to its `settings.gradle`, the
dependency `com.audiopile:core`, and the JitPack repository for NewPipeExtractor. Gradle then builds core's jar from
the current sources.

## Package ownership

| Package | Owns | May import |
|---|---|---|
| `model` | Immutable value types: `LinkType`, `SharedLink`, `ProviderTrack`, `ProviderPlaylist`, `StoredTrack`, `StoredPlaylist`, `PlaylistDocument`, `AudioSettings`, `AudioFormat`, `StableIds` | none |
| `interfaces` | Contracts the host or an engine implements (all prefixed `I`) and `AudioPaths`, the single owner of the `../Music/<folder>/<file>` path form | `model` |
| `image` | Pure-Java JPEG (baseline and progressive) and PNG decoding, scaling and JPEG encoding behind `CoverArtResizer` (256x256, JPEG quality 85, at most 128 KB) | none |
| `metadata` | Reading and writing tags in M4A, MP3 and WebM files | `model` |
| `store` | `CsvPlaylistStore` (the only Store; CSV files), `InvalidStoreException`, the blacklist and the CSV column mapping | `model`, `interfaces` |
| `importing` | `ImportWorkflow` and its three actions, `MultiPlaylistWorkflow`, provider registry, page reader, matching, retry, metrics | `model`, `interfaces`, `store` |
| `importing.providers.*` | One importer per provider: `amazon`, `apple`, `spotify`, `youtube` | `model`, `interfaces`, `importing` |
| `downloader` | YouTube search and download through NewPipe, HTTP download, CoverArt download, the M4A repackager | `model`, `interfaces`, `image`, `metadata`, `importing`, `importing.providers.youtube` |
| `library` | `ImportLibrary` (Audio and M3U files), `PortableAudioIndex`, `LocalPlaylists` (merging and renaming), M3U encoding, playlist names | `model`, `interfaces`, `metadata`, `store`, `importing` |
| `enrichment` | Filling blank tags and covers of library audio: `MusicBrainzSource`, `MetadataMatcher`, `EnrichAudioAction`, `EnrichmentWorkflow` | `interfaces`, `metadata`, `importing` |
| `staging` | `MemoryImportStaging` and `SqlImportStaging`, the two `IImportStaging` implementations that hold parsed playlists during a multi-playlist job | `model`, `interfaces` |
| `stats` | Performance stats: `IPerformanceRecorder`, `NoPerformanceRecorder`, `PerformanceStatsStore`, `JobStatus`, `JobPerformanceRecord`, `DownloadTiming`, `FailureTrace`, `TimingDownloaderFactory` | `model`, `interfaces` |
| root | `PlaylistImportJob`, `MultiPlaylistImportJob`, `AudioImportJob` and `EnrichmentJob` (the facades that wire everything together), `DeveloperOptions`, `RunWiring` | any |

`checkPackageDependencies` fails the build when a package imports one that is not in its row above, which keeps the
package graph free of cycles. Update the table in `core\build.gradle` and in this guide together when the layering
changes. `checkPlatformNeutral` fails the build on any `android.`, `androidx.`, `java.sql.`, `javax.imageio.` or
`java.awt.` import in `core`.

## Run flow

| Input | Step and responsibility | Output |
|---|---|---|
| `Host`, `Options`, playlist link | `PlaylistImportJob.run` removes work folders older than a day that an ended process left behind (`WorkFolders`), opens the CSV Store (invalid CSV fails with `DRIVE_STORE_INVALID`) and builds the downloader factory, `ImportLibrary` and `ImportWorkflow` | A configured workflow |
| Link | `ImportPlaylistAction`: provider importer reads the playlist; the Store gets the playlist and new Tracks; blacklisted Tracks are removed | `Prepared` stage |
| `Prepared` stage | `DownloadAudioAction`: Tracks with the same identity are grouped, groups download in bounded parallel batches, and changed rows are written to the Store once when the step ends | `Downloaded` stage |
| `Downloaded` stage | `PublishPlaylistsAction` (runs in a `finally`): writes the M3U document, marks Tracks published, stamps the sync time on full success, reconciles the audio index with the Store | `ImportWorkflow.Report` |

A concurrent import into the same library root is serialised by one lock per `ILibraryRoot.id()` in
`PlaylistImportJob`. A failed audio-index reconcile after a successful run rolls the sync time back; a failure in the
run itself stays the primary exception and the reconcile failure is attached as suppressed.

Publication adds downloaded songs that are not marked `published` to the end of the local playlist. When the file is
missing, it is created with every downloaded song of all remote playlists that have this `local_playlist`. An entry with
the same path, or the same title, length and an artist in common, is not added twice.

`ImportStages` validates the data passed between steps. `ImportRun` owns the run ID, counters and the list of committed
audio. Downloaders made by the factory close with their group; a downloader passed in by a caller stays the caller's.

`DownloadRetryHandler` maps `NO_MATCH` and `AUTH_REQUIRED` to `AUDIO_SEARCH` (another search result; for
`AUTH_REQUIRED` the failed link is excluded) and `ACCESS_DENIED` (HTTP 403) to `NEW_STREAM_LINK`. A 403 is a bad stream
link from one extraction, so `YouTubeAudioDownloader.download` discards its selected stream on `ACCESS_DENIED` and the
next attempt re-extracts a link for the same video. `AudioSourceRecovery.recover` holds that state (chosen URL, search
variant, excluded URLs, fresh-download flag): the first refusal of a URL keeps the URL; a second refusal of the same URL
excludes it and searches another video. A Track stops after three attempts and keeps the failure code of the last one.

`SingleTrackDownload` gives a host feature that needs one Audio file (a recommended song, or `AudioImportJob`) the same
behaviour: it opens one downloader from an `IAudioDownloaderFactory`, runs it under `DownloadRetryHandler` with the
same `AudioSourceRecovery`, and copies the finished file into a caller-owned folder before the downloader closes.
`NewPipeClient.related` and `mix` list related videos and radio-mix videos as `AudioCandidate`s.

### Merging and renaming local playlists

`LocalPlaylists` holds the rules. The host implements `LocalPlaylists.IFiles` for its files and prevents imports from
running at the same time.

| Input | Step and responsibility | Output |
|---|---|---|
| Source and target playlist | `PlaylistPublication.combine` keeps the target as it is and adds the source songs it does not have to the end. Sync uses the same check: the same path, or the same title (ignoring text in brackets), length within two seconds and an artist in common. | Combined entries |
| Remote playlists whose `local_playlist` is the source | One Store write makes them belong to the target. | Updated rows |
| Combined entries | Save the target, then delete the source. A failure puts the previous rows back, so the merge can be tried again without adding songs twice. | One playlist |

A rename changes the file first and then the `local_playlist` of its remote playlists. When those cannot be saved, the
file gets its old name back.

### Provider details

`ProviderTrack` carries `album`, `albumArtist` and `genre` from the provider through the Store to the file's tags. They
take no part in `identity()` or in file names, so audio is matched as before.

| Input | Step and responsibility | Output |
|---|---|---|
| Apple playlist page | `AppleMusicPlaylistImporter` looks the songs up through the iTunes lookup, 150 ids at a time. A failed lookup leaves the remaining songs without these details and the import goes on. | Genre and album artist |
| YouTube video being downloaded | `YouTubeDescription` reads the album from the description YouTube generates for official audio. `YouTubeAudioDownloader` uses it when the Track has no album. | Album |

### Filling missing details

| Input | Step and responsibility | Output |
|---|---|---|
| Library audio, its length | `EnrichAudioAction` reads the file's tags. A file with a cover, genre, album and album artist ends here. | What is missing |
| Title and artist | `MusicBrainzSource` searches recordings, one request every 1.1 seconds. A busy answer is tried up to 20 times, one to three seconds apart or as long as the server asks; a lost connection is tried three times. | Possible recordings |
| Possible recordings | `MetadataMatcher` accepts equal title, artist and version words with a length within 5 seconds or 3%, whichever is larger. If the file names another album, only its genre is filled. | One match, or none |
| Match | `CoverArtFetcher` loads the front cover from the Cover Art Archive when the file has none. | 256x256 JPEG |
| Details and cover | `ILibraryRoot.rewriteAudio` edits a private copy with `AudioMetadata.fillMissing` and swaps it in under the library lock. | Updated audio file |

A host that passes `addCovers=false` gets the text details only. Lookups happen outside the library lock. `SourceUnavailableException` ends the run and its reason is kept in
`EnrichmentReport.stopped()`; files filled before it stay filled. Requests identify themselves as `Audiopile/0.1.0`.

### Cancellation and cleanup

`DownloadBatches` checks `ICancellation` every 250 ms while its tasks run, so a stop is noticed even when every
download is blocked on the network. It then calls `IAudioDownloaderFactory.cancel()`, which disconnects the running
downloads, and joins its threads before the run publishes the Tracks that did finish. The multi-playlist job uses
the same path. Each downloader deletes its whole work folder on `close`, including audio that failed validation.

### Multi-playlist run flow

`MultiPlaylistImportJob.run` owns the job lifecycle and `MultiPlaylistWorkflow` the per-playlist pipeline. Both reuse
the single-playlist actions: `ImportPlaylistAction.execute(ProviderPlaylist)` (the part of the single import that runs
after the provider was read), `DownloadAudioAction.download` and `PublishPlaylistsAction`.

A pool of workers (the configured parallel downloads, 1-10) each takes one playlist at a time and processes it
completely before taking the next, so the waiting for slow providers overlaps and a playlist is published as soon as
its own Tracks are done. A worker downloads its playlist's Tracks one after another. A Track that occurs in several
playlists is fetched once: `DownloadAudioAction` keeps a lock per Track identity, so the other worker waits and then
reuses the saved Audio (or the recorded failure).

| Input | Step and responsibility | Output |
|---|---|---|
| Links | **Lifecycle**: open the recorder and staging, recover stale jobs, register the job (`RUNNING`), open the run wiring (shared with `PlaylistImportJob.open`) | A started job |
| Links | **Prepare** (`process_playlists`): canonicalise, drop duplicates, give each link its position; a link that cannot be canonicalised becomes a failure row | Links for the workers |
| One link per worker | **PARSE** (`playlist_extract`): read the link and write the playlist and Track rows to the staging with the parse time; a link that cannot be read becomes a failure row and ends there | Staged playlist |
| Parsed playlist | **STORE** (`import_playlist`): `ImportPlaylistAction.execute`, one playlist at a time; an `ImportFailure` (for example a name clash) fails only that playlist | Store rows |
| Stored playlist | **DOWNLOAD** (`download_audio`): `DownloadAudioAction` downloads each distinct Track of the playlist once and checkpoints every occurrence | Audio files; per-occurrence outcome |
| Downloaded playlist | **PUBLISH** (`publish_playlists`): one playlist at a time. A failure of one playlist's publication (for example its previously published M3U no longer exists) fails only that playlist. Stored playlists that no worker published (after a failure or cancellation) are published at the end; failures are collected, the first stays primary | M3U files, sync stamps |
| Outcome | **Lifecycle end** (`finally`): delete the job's staged rows, write the final stats record. `InterruptedException` gives `CANCELLED`, any other exception `FAILED` with its trace, otherwise `COMPLETED` or `PARTIAL` | `Report` |

A playlist is stamped as synced only when its own downloads finished and none of its own Tracks failed
(`ImportRun.finishDownloads`, `ImportRun.completedWithoutFailure`), so a failure in another playlist does not hide a
failure in this one. The total number of Tracks grows while more playlists are parsed, and `downloadMillis` is the
sum of the per-playlist download times, which overlap in wall time.

Store rows are written once per playlist step: the import step appends all of a playlist's new
Tracks with one `IPlaylistStore.putTracks`, the download step collects the rows whose outcome changed in a per-call
buffer and writes them once when its call ends (also after a failure or cancellation), and publication marks its
Tracks published with one write. A reused Track whose row did not change writes nothing. The audio index is the
durable record of downloaded Audio, so a crash loses only unflushed rows and the next run rediscovers the Audio.

### Progress reporting

The workers run in parallel, so progress is a snapshot of the whole job. Every
`ImportProgress` update carries the run-wide counters (Tracks found so far, completed, downloaded, reused, failed)
and, for a multi-playlist job, `playlistsFinished` of `playlistsTotal`. A playlist counts as finished when its
pipeline ends, published or failed (`ImportRun.playlistFinished`); a cancelled playlist is not counted. The `stage`
names only what the latest update was about (`reading_playlist`, `downloading`, `updating_playlists`,
`playlist_finished`). The Android app shows "N of M playlists done" and a playlist-based progress bar from these
counts, the latest activity as one line, and, when the job ends, the failed playlists with their codes.

### Staging

`IImportStaging` holds the parsed playlists of a job, so the staged rows show what each link returned.
`MemoryImportStaging` is used when database staging is off; `SqlImportStaging` keeps the rows in the
`import-staging` database, keyed by job id. Rows are deleted when the job ends (including failure and
cancellation). A row whose job was never registered with `begin` is rejected. When the process dies mid-job the rows
remain until the next job, which deletes the staged jobs that are older than the stale threshold (24 hours, and any
job the stats mark `ABANDONED`).

### Performance stats

`IPerformanceRecorder` is `NoPerformanceRecorder` unless `DeveloperOptions.recordPerformance` is on, in which case
no database is opened at all. `PerformanceStatsStore` writes to the `performance-stats` database. Every write is
best-effort: a failure is counted and ignored, so stats can never change a job's outcome. Rows are deleted
7 days after the job's start (an injected `java.time.Clock` makes this testable), with their timing rows, when the
store is opened and after each job. Per-download timings come from `TimingDownloaderFactory`, which decorates the
downloader factory because the `ImportMetrics` download events carry neither the attempt number nor the error code;
the `ImportMetrics` contract is unchanged.

| Table | Columns |
|---|---|
| `job_performance` | `job_id`, `status` (`RUNNING`, `COMPLETED`, `PARTIAL`, `FAILED`, `CANCELLED`, `ABANDONED`), `started_at`, `finished_at` (epoch ms), `total_millis`, `parse_millis_total`, `parse_millis_avg`, `playlists_total`, `playlists_failed`, `download_millis_total`, `tracks_total` (distinct), `downloaded`, `reused`, `failed`, `failure_class`, `failure_trace` (full stack trace with messages and causes) |
| `download_timing` | `job_id`, `sequence`, `outcome` (`downloaded`, `failed`), `millis`, `attempts`, `error_code` |

The failure trace holds exception messages and is a developer diagnostic: it stays in this database and is never
shown to the user or logged.

## Audio download contract

The [pinned NewPipe API](https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.27.1)
is isolated behind `YouTubeAudioDownloader.IExtractor`, implemented by `NewPipeClient`. Offline tests inject this port
and HTTP connections without initializing the SDK or accessing the network.

| Input | Boundary / operation | Output |
|---|---|---|
| Public playlist URL | `PlaylistInfo` plus continuation pages, with typed metadata adaptation | `ProviderPlaylist` |
| Recording metadata | `SearchInfo`, capped to five candidates for shared matching | Canonical watch URLs |
| Selected watch URL | `StreamInfo`, progressive audio-only URLs with original/unspecified audio track type | Offered M4A/WebM streams and native bitrates |
| Immutable job preferences | `AudioFormat.select`: highest offered bitrate at/below preference, otherwise lowest above; unknown bitrate last | One matching-container source or explicit unavailable-format failure |
| Source URL and owned staging file | `HttpAudioDownloader` requests 10 MiB ranges from byte zero, validates responses and resumes short transfers within the existing attempt budget | Complete original audio |
| Complete source audio and attribution | Container tags, followed by publication through `ILibraryRoot` | Music-relative tracker entry and portable M3U path |

The host passes the format and bitrate once per run as `AudioSettings`. Existing
Store and tracker hits reuse audio.

Every request includes a bounded `Range`. A `206` must match the requested
start, end and source total; a `200` restarts the owned file. Smaller valid
ranges continue without consuming song retries.

### Download transfer performance

Local Java 17 / NewPipe v0.27.1 measurements on 2026-12-02 compared the same
source's whole-file and bounded-range transfers:

| Transfer | Payload | Transfer time | Average speed |
|---|---|---|---|
| Whole-file request, stopped after the sample window | 0.39 MB, incomplete | 12.07 s | 33 KB/s |
| Production ranged downloader | 5.68 MB, complete | 0.58 s | 9.76 MB/s |
| Forced interruption at 1 MiB, then resume | 5.68 MB, complete | 0.57 s | 9.99 MB/s |
| Production downloader across two chunks | 14.37 MB, complete | 1.42 s | 10.12 MB/s |

MB/KB are decimal; range sizes are binary MiB. Times include connection setup
and temporary-file writes, excluding extraction, preparation and publication.
First-recording extraction took 1.80 s. These are local results, not guaranteed
Android speeds.

Resumed bytes matched by SHA-256. An independent M4A reader checked tags and
duration; Android integrity checks also verify AAC samples, decoding and seeking.

| Container | Preparation and tagging |
|---|---|
| M4A | The pure-Java `M4aRepackager` copies encoded AAC without conversion. Tagging rewrites `moov` while preserving media offsets and unrelated iTunes tags. Fragmented input must first be prepared. |
| WebM | Matroska text tags are appended without moving clusters or cues. |
| MP3 | Existing ID3 attribution remains readable. |

Preparation modifies owned staging only; cancellation preserves the source and
removes partial output. M4A parsing supports ISO and Android QuickTime `meta`.

## Saved data

[The Audiopile folder and its data](library-data.md) explains every file and column. This table names the classes that
own them.

| Data | Owner | Rules |
|---|---|---|
| Playlist and song CSVs | `CsvPlaylistStore`, `StoreColumns`, `CsvCodec` | The Store is held in memory and each change rewrites the affected file. If the second of two files cannot be written, the first is restored. Old files without newer columns load with defaults; columns that are no longer used, such as `document_uri`, are dropped at the next write. |
| Blocked songs | `TrackBlacklist` | `ImportPlaylistAction` removes blocked songs before any download starts, including on a retry. |
| Download attempts | `DownloadAudioAction` | Saved with the run ID. A resumed run keeps its count; a retry you start gets three new attempts. |
| Sync time | `PublishPlaylistsAction` | Set only when every song succeeded and the playlist was published. |
| M3U files | `M3uCodec`, `SafeTextReplacement` | Playlist directives, song directives and trailing comments survive edits. Directives before the first song's `#EXTINF` belong to the playlist. |
| Audio records | `PortableAudioIndex` | `data/downloaded.json` is trusted without checking the files; malformed JSON fails. A legacy `Music/downloaded.json` is merged, with current records winning, and removed only after the new file is verified. |

Serialising the whole file is fast enough to save after each step. Medians of seven samples on a desktop JVM, without
device storage time:

| Rows | CSV | `downloaded.json` |
|---|---|---|
| 184 | 1.85 ms | 1.33 ms |
| 1,000 | 6.82 ms | 6.64 ms |
| 10,000 | 22.49 ms | 43.20 ms |

## Extension points

- **Add a provider.** Add `importing/providers/<name>` with an importer implementing `IPlaylistImporter` (usually by
  extending `ProviderPlaylistImporter`) and a links class that recognises the URL, register it in
  `PlaylistImportJob.importers`, and add a `Provider` value in `model`. Raise `ImportFailure.sourceFormatChanged` when
  the provider's data is recognised but cannot be read, and keep it distinct from unavailable or incomplete playlists.
  Add a provider test that reads a saved page
  fixture so no network is used.
- **Add a host.** Implement `ILibraryRoot`, `IStoreDatabases`/`ISqlDatabase` (only for the developer databases),
  `IBrowserSession` (only if Amazon Music is needed) and, for text files, `ITextFiles`. Follow the `core-cli`
  adapters.

## Saved names

These names are stored in existing libraries and audio files, so they keep their older wording
even though the code says Track and CoverArt. Do not rename them without a data migration.

| Kind | Names |
|---|---|
| CSV headers | `song_id`, `song_title`, `song_url`, `song_key`, `artwork_url`, `playlist_artwork_url`, `album_artist`, `genre`, `local_playlist` |
| Developer databases | `import-staging.sqlite` (tables `staged_job`, `staged_playlist`, `staged_track`) and `performance-stats.sqlite` (tables `job_performance`, `download_timing`); both are disposable and recreated when their schema version (`PRAGMA user_version`) changes |
| Files | `all_songs.partial.csv`, `amazonmusic.playlists.csv` |
| Audio tags | `song_id` (custom tag in MP3 and M4A files), `SONG_ID` (WebM) |
| JSON | the `song` key in the downloaded-Audio index; Apple `kind` value `song` |

## Failure codes

`ImportFailure.Code` values reach the host through `ImportFailure`. `DRIVE_STORE_INVALID` means the Store's CSV files
could not be parsed (the host should ask the user to repair them); the Store is CSV only, so there are no other
Store codes.

## Testing

- Tests live with their module: `core\src\test` and `core-cli\src\test`, in the same package as the class under test.
- They use fakes for the library root, Store databases, browser, downloader and provider pages; no test uses the
  network or needs a device.
- `ImportWorkflowTest` covers the three-step run end to end with fake adapters, including the 403 retry with another
  link; `HostAdaptersTest` and `PlaylistImportJobTest` cover the `core-cli` adapters and the facade.
- The multi-playlist job is tested through a package-private wiring seam (`RunWiring.IFactory`, an injected `Clock`
  and stale threshold) with fake providers. `MultiPlaylistJobScenarios` holds the scenarios (a Track shared by two
  playlists downloads once, a failing playlist gives `PARTIAL`, cancellation, failure, no staged rows left);
  `MultiPlaylistImportJobTest` runs them with the developer switches off and checks no database is opened. `core` has
  no JDBC, so `core-cli` runs the same scenarios over real SQLite (`MultiPlaylistImportJobSqlTest`, which adds the
  recorded stats, full failure trace, 7-day expiry and stale-job recovery) and the staging contract
  (`ImportStagingContractTest`, run by `MemoryImportStagingTest` and `SqlImportStagingTest`). `core-cli` reuses the
  `core` test classes through `testImplementation project(':core').sourceSets.test.output`.
- `M4aRepackagerTest` repackages a generated fragmented M4A; image tests use generated baseline and progressive JPEG and PNG data.
- Run everything from `audiopile-core` with `gradle :core:test :core-cli:test :core:checkPlatformNeutral :core:checkPackageDependencies`.
  Test reports are written to `core\build\test-results\test` and `core-cli\build\test-results\test`.
- A real import is a manual check: run `core-cli import <playlist-url> --root <folder>` against a public playlist.
  Some YouTube videos refuse download (`access_denied`); those Tracks are retried with a new stream link and, if
  every attempt is refused, reported as failed and can be retried with `--retry-only`.
- A real multi-playlist check: `core-cli import-many <url> <url> --root <folder> --database-staging --record-performance`
  and inspect `<state-dir>\performance-stats.sqlite`.
