# Android development

[Back to Audiopile](../../README.md) | [Android usage](../../audiopile-app/README.md)

## Ownership and dependencies

| Module | Responsibility |
|---|---|
| `importing` | Shared provider contracts/routing, canonical metadata, portable identity/signatures, matching, ID3 codec, retry policy and effect-injected workflow |
| `importing/audio` | Validated format/bitrate settings, owned Java downloads, HTTP range resume and M4A/WebM attribution |
| `importing/providers/amazon`, `apple`, `spotify`, `youtube` | Each provider owns its URL rules, playlist adapter and metadata parser where applicable; provider tests mirror these packages |
| `data/catalog` | Shared column contract and interchangeable SQLite/CSV repositories |
| `data/storage` | SAF lifecycle, tracker/M3U mutations, remote catalog browsing and individual playlist actions |
| `jobs` | Independent WorkManager requests, foreground lifecycle, cancellation and safe progress/metrics |
| `ui` | Lifecycle-observed playlists/jobs, sharing intake and settings |

`ui/settings` owns library/backend/parallelism and audio-preference controls and asynchronous catalog
migration; the home view model handles playlist state only. Configuration
changes retain the shared import lock and active-job guards. The drawer header
references the launcher mipmap.

Circular 40dp provider drawables (`ic_provider_*`) identify Apple Music,
Amazon Music, Spotify and YouTube Music catalog rows and remote headers. Logo paths
come from [Simple Icons 14.0.0](https://github.com/simple-icons/simple-icons/tree/14.0.0/icons)
under [CC0](https://github.com/simple-icons/simple-icons/blob/14.0.0/LICENSE.md);
brand colors and circular backgrounds are embedded in the vector resources.
Provider badges retain their display bounds, with a thin theme-aware green ring
and an inset brand-colored disc.

Shared type and widget styles live in `res/values/styles.xml`; day/night color
resources provide neutral light and charcoal palettes with green selection
accents. Both themes inherit the same base theme, including system-bar styling.
Library rows use flat, zero-elevation surfaces, while settings and download
groups use restrained rounded panels. Tab backgrounds are stateful pills;
their navigation and the local/remote library switch retain the existing view
model contracts. Playlist headers keep their existing coordinated scrolling.
Action artwork uses 24dp vectors inside touch targets of at least 48dp;
provider badges remain vectors at their existing display sizes. Launcher PNGs
use Android's mdpi through xxxhdpi density variants: 48-192px for legacy icons
and 108-432px for adaptive layers. Android selects the matching density rather
than decoding a full-size design reference. Reference screenshots and artwork
are not bundled in the app.

The Downloads floating action button validates pasted links through the same
importer registry as Android share intents. Both entry points call one queue
handler for WorkManager submission and folder/notification prompts.

The home header selects local M3U summaries or remote catalog summaries.
Remote rows use source URLs as identities, including unpublished playlists;
aggregate catalog queries provide song counts without loading every song.
Captured load generations prevent results from a previous mode replacing the
current list. Remote details display catalog occurrences without row menus or
membership editing; the header shares the source URL as plain text. Local
playlist rows retain their audio sharing and folder actions.

**Sync** reads all supported catalog sources and submits the existing
`PlaylistImportWorker` with `retry_only=false`. Unique pending work per source
suppresses repeated Sync taps. The shared workflow handles incremental song
reuse, download and publication; it is not replaced by a separate sync pipeline.
SQLite schema version 2 adds and backfills `playlists.playlist_type` from source
URLs. CSV exports include the same column, and legacy CSV readers infer missing
or unknown type values from the URL.

The list-row menu and detail toolbar share `PlaylistActionsViewModel` and the
effect-injected `PlaylistActions` service. Local sync resolves its document URI
to the imported catalog source; unlinked M3Us return a clear message. Individual
sync checks every pending source before using the existing unique sync request.
Deletion holds the configuration/import lock and refuses unfinished jobs.
Local deletion accepts only M3U/M3U8 documents directly in the granted Playlists
directory. Remote deletion removes only that source and its song occurrences;
local M3Us, audio and tracker records remain intact. SQLite deletion is
transactional and failed portable export restores its catalog checkpoints.
CSV deletion writes song removal first and restores those rows if the playlist
write fails; the two-file pair retains its existing nontransactional boundary.

Download swipe actions share the same retry handler as the tile button.
Removal persists logical-job IDs in app-private preferences, hiding every retry
attempt of that record without pruning unrelated WorkManager requests or
modifying library files. Active jobs remain visible; Undo clears the removal.

Playlist song menus resolve audio and parent directories through SAF on the
playlist view model's executor. Share intents grant temporary read access to
the selected content URI. Folder viewing uses the directory MIME type and
handles missing external apps. A coordinated app bar scrolls the playlist
header with the existing RecyclerView, keeping song indices and drag/reorder
semantics unchanged without wrapping the list in an unbounded scroll view.

The application configures one WorkManager execution thread instead of a
dependent chain. A failed/cancelled request therefore does not block unrelated
jobs. The WorkManager task executor remains separate. A configuration lock
prevents catalog migration/root changes from racing active imports.

Within one job, `DownloadBatches` processes unique song identities in complete
batches, defaulting to three and clamping the saved maximum to 1-10. Each song
owns a downloader, staging directory, extraction thread and HTTP connection.
Only stateless SDK HTTP configuration is shared. Catalog operations and tracker/audio
publication are serialized, while network extraction/transfers can overlap.
Cancellation stops the owning group and joins its tasks before finalization.

The workflow receives source, downloader, library, catalog, cancellation,
progress and timing dependencies. SDKs initialize only for a requested import.
NewPipe Extractor `v0.27.1` comes from JitPack, restricted to the TeamNewPipe
dependency group. Java 17 and NIO core-library desugaring support API 26+.
Python and FFmpeg are removed from the Android dependency graph. The SDK
version is compiled into BuildConfig; extractor updates require rebuilding the app.
Upstream licensing is [GPL-3.0-or-later](https://github.com/TeamNewPipe/NewPipeExtractor/blob/v0.27.1/LICENSE).

## Playlist providers and canonical metadata

`Playlist(url)` detects its `PlaylistType` without network access. The abstract
`PlaylistImporter` validates the request and its returned source identity around
provider-specific `canonicalUrl` and `extract` implementations. All providers
return the same immutable `RemotePlaylist` / `RemoteTrack` records.
`PlaylistImporterRegistry` receives its adapters from `AudiopileApplication` and
routes both mixed-link shares and worker requests. Add a subclass and register
it in that composition root to extend provider support; the workflow stays unchanged.
Workers inject their group's metadata reader through `createPlaylistImporters`,
so source extraction shares the job's runtime ownership, cancellation and metrics.
The UI registry's reader initializes the Java SDK only if extraction is requested.

| Input | Adapter / transformation | Output |
|---|---|---|
| Public Amazon playlist | `AmazonPlaylistImporter` collects rendered virtual rows in an owned WebView. | Audiopile playlist and ordered tracks |
| Public Apple Music playlist | `AppleMusicPlaylistImporter` receives a `PlaylistPageReader`; `ApplePlaylistMetadata` selects the requested playlist's embedded server-data sections, excluding recommendations and rejecting known count mismatches. | The same Audiopile records |
| Public Spotify playlist | `SpotifyPlaylistImporter` reads the requested entity's base64 `initialState`, adapting V2/V3 metadata. A same-playlist embed expands a preview when its ordered prefix and count are consistent. | The same records, retaining the reported total and marking capped lists as partial |
| Public YouTube/Music playlist | `YouTubePlaylistImporter` receives a typed `PlaylistImport` backed by `NewPipeClient`. Available pages are followed; `NewPipePlaylistMetadata` preserves occurrences, uploader attribution and native ID case, skipping invalid/private/deleted entries. | The same records, retaining known source totals and marking incomplete or unknown totals unverified |
| Canonical track | Existing catalog/tracker lookup, direct source-video selection or YouTube matching, bounded retry/download, container tagging and SAF publication. | Original M4A/WebM, tracker/catalog and M3U |

`songId`, title, artist, album, position, duration in seconds and source URL form
the provider-independent contract. Amazon IDs and portable schemas are unchanged;
Apple catalog IDs use `apple:` prefixes in the existing ID field. Spotify IDs
use `spotify:` followed by the lowercase hexadecimal encoding of the native ID's
ASCII bytes: this preserves Spotify's case-sensitive IDs through existing
case-folding Android/Python indexes. YouTube uses the same lossless byte encoding
with a `youtube:` prefix. `ImportIds.providerSongId` preserves the existing Spotify
encoding. Native Spotify/YouTube IDs remain in source URLs.
Provider IDs are not interchangeable recording IDs.

YouTube playlist hosts normalize to `www.youtube.com/playlist?list=<id>`, preserving
ID case. NewPipe playlist requests follow continuation pages without an
application-imposed track cap. A source-reported total and all pages are required
for verified completeness. Continuation failures retain already exposed tracks
as partial; cancellation propagates. Uploader supplies artist attribution;
album is empty when unavailable and source duration remains optional.
The downloader tries a valid source video first, then retains existing bounded
search fallback and exclusion behavior on subsequent attempts.

`HttpPlaylistPageReader` owns bounded HTTP transport, cancellation and connection
cleanup; each importer injects its provider's redirect rules. Spotify's public
page and embed can expose fewer songs than the reported total. The importer
returns the largest consistent exposed list with `countVerified=false` and the
original `expectedCount`. The workflow downloads those available songs and the
Downloads tile identifies the partial playlist. If the embed fails, the valid
page preview remains usable; cancellation still propagates. Embed-only entries
may lack album metadata. No authenticated Spotify
API integration is configured; its documented
[playlist-items endpoint](https://developer.spotify.com/documentation/web-api/reference/get-playlists-items)
restricts access to owned/collaborative playlists.

## Typed workflow actions

`ImportAction<I, O>.execute` declares each stage's input and output.
`andThen` requires the next action's input to match the previous output.
`ImportWorkflow` composes import and download actions, then executes publication
in `finally`, including cancellation and failures. If publication also fails,
the original failure remains primary and the publication failure is suppressed.

| Input | Action | Output |
|---|---|---|
| `Request`: typed playlist and retry-only flag | `ImportPlaylistAction` extracts and validates metadata, saves the catalog and appends new occurrences. Retry-only requests use existing catalog metadata. | `Prepared`: catalog playlist and ordered song records |
| `Prepared` | `DownloadSongsAction` reuses or downloads grouped identities in bounded batches and saves per-occurrence results. | `Downloaded`: prepared records and a complete `DownloadSummary` |
| `PublicationRequest`: optional playlist and committed-song snapshot | `PublishPlaylistsAction` publishes pending successes and always attempts portable metadata export. | `Published`: optional playlist and newly published occurrence count |

`ImportContracts` copies collections and validates playlist membership, count
consistency and publication state. `ImportRun` holds only run-scoped lifecycle
state, counters and the committed-audio journal needed by finalization.
Workflow-level timing wraps actions using the shared metrics run ID; actions
have no separate IDs. Each song's downloader is owned by a try-with-resources
scope and batch tasks finish before final publication.

WorkManager UUIDs identify execution attempts. A persistent `job:` tag identifies
the logical Downloads tile. Explicit retries retain that tag but receive a fresh
UUID/three-attempt budget; unique work prevents duplicate active retries. The UI
selects the latest attempt per logical job, leaving separate shares independent.
Only `FAILED` requests and `SUCCEEDED` requests with failed tracks allow retries.
Historical requests without tags use their original UUID as their logical ID.

## Java downloader library contract

The [pinned NewPipe API](https://github.com/TeamNewPipe/NewPipeExtractor/tree/v0.27.1)
is isolated behind `NewPipeDownloader.Extractor`. Offline tests inject this port
and HTTP connections without initializing the SDK or accessing the network.

| Input | Boundary / operation | Output |
|---|---|---|
| Public playlist URL | `PlaylistInfo` plus continuation pages, with typed metadata adaptation | `RemotePlaylist` |
| Recording metadata | `SearchInfo`, capped to five candidates for shared matching | Canonical watch URLs |
| Selected watch URL | `StreamInfo`, progressive audio-only URLs with original/unspecified audio track type | Offered M4A/WebM streams and native bitrates |
| Immutable job preferences | `AudioFormat.select`: highest offered bitrate at/below preference, otherwise lowest above; unknown bitrate last | One matching-container source or explicit unavailable-format failure |
| Source URL and owned staging file | `HttpAudioTransfer` requests 10 MiB ranges from byte zero, validates responses and resumes short transfers within the existing attempt budget | Complete original audio |
| Complete source audio and attribution | Container tags, followed by existing SAF publication | Music-relative tracker entry and portable M3U path |

Preferences use `preferred_audio_format` (default `m4a`) and
`preferred_audio_bitrate` (default `192`) in the existing library preferences.
Supported bitrates are 96/128/160/192/256/320 kbps. Invalid stored settings
recover to defaults. Each worker captures preferences once; existing catalog/
tracker hits reuse audio regardless of its extension or the new preference.
Selection does not transcode or promise an unavailable bitrate.

Every request includes a bounded `Range`, including fresh downloads. The final
range is capped at the known source length; smaller valid source ranges are
followed without consuming song retries. `206` responses must match the requested
start, stay within the requested end and retain a consistent total. A server
returning `200` restarts/truncates the owned file rather than appending.
See the [controlled transfer measurements](../../audiopile-app/README.md#download-transfer-performance).

`M4aAudioContainer` uses Android `MediaExtractor` / `MediaMuxer` to copy encoded
AAC samples into a conventional MP4 container before tagging. Its temporary file
replaces only owned staging after successful completion; cancellation preserves
the source and removes partial container output. No codec conversion is performed.

M4A tagging then appends a rewritten `moov`, replacing the original with equal-sized
`free` space to preserve absolute media/chunk positions. Fragmented input is
explicitly rejected: relocating its initialization metadata after `moof` breaks
decoders even when tag-only readers succeed. Existing unrelated
iTunes tags are retained. Metadata parsing accepts both ISO full-box and
Android muxer's legacy QuickTime `meta` layout. WebM appends Matroska text tags and extends its Segment
without moving clusters/cues. Legacy MP3 ID3 reading remains supported.
Source files stay in owned private staging until complete and tagged.

## Persistence and recovery

SQLite is app-private and named from the selected root URI's hash. Both catalog
adapters use the same two relations and Python-compatible columns; extra columns
retain attempts, run ID, error codes, local paths and publication checkpoints.
SQLite bootstrap/migration is transactional. CSV documents use staged writes
and recoverable prior-document renames; the two-file pair is not transactional.

Attempt counts are saved before external work. Resuming the same request UUID
retains its three-attempt budget. Explicit retries get a new UUID. Downloader
internal retries are disabled.

Completed audio is copied from owned private temporary files into the selected
Music folder, then recorded in the portable tracker and catalog. Mandatory
finalization publishes pending successes and exports metadata. M3U
`#AUDIOPILE-KEY` comments identify imported occurrences, making recovery
idempotent even when earlier tracks were removed locally. The editor preserves
these comments while reordering; music players can ignore them.

Existing tracker entries are trusted, matching Python. An absent tracker is
seeded from MP3/M4A/WebM attribution; malformed JSON fails. ID3 standard/custom frames and filename
signatures are covered by synthetic cross-language fixtures. Playlist editing
never modifies audio tags.

The Android tracker is `data/downloaded.json`; its paths remain relative to
Music. On first access, `PortableAudioIndex` merges a legacy
`Music/downloaded.json` into it, with current data-folder entries winning path
conflicts. The data-folder write is staged and read back for verification before
the legacy file is removed. Invalid trackers and failed migrations preserve the
legacy file. Tag discovery runs only when neither tracker exists.
The desktop downloader retains its Music-folder tracker location.

## Background and storage boundaries

Workers use foreground `dataSync` notifications and cancel only their own
extraction threads and media connections. Amazon WebViews are created/destroyed on the main looper;
the waiting worker stays off-main-thread. Extraction and scrolling are bounded.
The default phone-visible location requires a SAF grant; the app does not
silently substitute private storage.

Per-run diagnostics contain outcomes and elapsed action/wall milliseconds, not
media, arguments or exception text. Records include the configured download
limit, extractor version, source preferences and peak concurrent audio operations.
The library retains at most 20 metrics
documents. Action spans are accumulated measurements, not additive wall time.

## Validation

`gradle :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` runs the Java
functional suite, packages the APK and checks Android API/resource usage.
Units fake network/process/storage effects and cover retries, resume,
cancellation, publication recovery, duplicate occurrences, matching, CSV
round-trips, Apple/Spotify/YouTube metadata adaptation and completeness, Spotify
and YouTube adapter composition through the shared workflow, owner-scoped Java
extraction cancellation, direct-video fallback, capped public imports, safe
tracker migration, provider routing, retry tile identity/
eligibility, bounded batch concurrency, preferred native stream selection,
validated HTTP ranges, M4A/WebM container tagging and legacy ID3 metadata.
Playlist-action units cover linked source resolution, pending-work suppression,
view-scoped deletion, lock/status failures and catalog/export recovery.
They perform no live downloads.

`gradle :app:assembleDebugAndroidTest` builds the opt-in Android integrity APK
without installing it. A bundled 2-second synthetic AAC fixture exercises the
same indexed fragmented layout as source downloads. The checks verify tag
readback through Audiopile and Android's independent metadata reader, encoded
AAC sample hashes, actual silent decoding, seeking and cancellation cleanup.
The fixture is generated from a 440 Hz sine wave; no third-party recording is used.

On an idle device, install updates and invoke instrumentation directly from
`audiopile-app`:

```powershell
$serial = 'YOUR_DEVICE_SERIAL'
gradle :app:assembleDebug :app:assembleDebugAndroidTest
adb -s $serial install -r app\build\outputs\apk\debug\app-debug.apk
adb -s $serial install -r -t app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb -s $serial shell am instrument -w -e class com.audiopile.app.importing.audio.AudioContainerIntegrityTest com.audiopile.app.test/androidx.test.runner.AndroidJUnitRunner
```

The build produces both APKs; `install -r` updates the existing packages while
retaining app data. `am instrument` runs only the named media integrity suite
and leaves the application installed. Keep these real media checks separate
from ordinary offline units and finish active imports before running them.
Obtain approval before running tests that delete files or playlists.

Use Gradle's `connectedDebugAndroidTest` task only on disposable test devices:
its managed cleanup can uninstall the target application and erase private
settings and download history. Do not use that cleanup on a personal library.

`python -m unittest src.tests.test_id3_interop` verifies that Python Mutagen and
the download tracker consume a Java-generated synthetic ID3v2.3 fixture.
Java tests also consume the corresponding Mutagen-written fixture.

Live provider extraction, actual downloads and OEM background
limits require separate on-device acceptance checks. Compilation and offline
tests alone do not verify those integrations.
