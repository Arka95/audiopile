# Android development

[Back to Audiopile](../../README.md) | [Android usage](../../audiopile-app/README.md)

## Ownership and dependencies

| Module | Responsibility |
|---|---|
| `importing` | Provider routing/adapters, canonical metadata, portable identity/signatures, matching, ID3 codec, retry policy and effect-injected workflow |
| `data/catalog` | Shared column contract and interchangeable SQLite/CSV repositories |
| `data/storage` | SAF document lifecycle, portable tracker, M3U codec and serialized playlist mutations |
| `jobs` | Independent WorkManager requests, foreground lifecycle, cancellation and safe progress/metrics |
| `ui` | Lifecycle-observed playlists/jobs, sharing intake and settings |

The application configures one WorkManager execution thread instead of a
dependent chain. A failed/cancelled request therefore does not block unrelated
jobs. The WorkManager task executor remains separate. A configuration lock
prevents catalog migration/root changes from racing active imports.

Within one job, `DownloadBatches` processes unique song identities in complete
batches, defaulting to three and clamping the saved maximum to 1-10. Each song
owns a downloader, staging directory and process IDs; runtime initialization and
the stable-version check are shared. Catalog operations and tracker/audio
publication are serialized, while network extraction/conversion can overlap.
Cancellation stops the owning group and joins its tasks before finalization.

The workflow receives source, downloader, library, catalog, cancellation,
progress and timing dependencies. SDKs initialize only for a requested import.
yt-dlp/FFmpeg use `youtubedl-android` 0.18.1 from Maven Central; native libraries
use legacy JNI packaging for extraction.
The downloader checks the stable yt-dlp channel lazily and records the verified
release tag. Successful checks are reused within the process; a new job can
retry a failed check.

## Playlist providers and canonical metadata

`Playlist(url)` detects its `PlaylistType` without network access. The abstract
`PlaylistImporter` validates the request and its returned source identity around
provider-specific `canonicalUrl` and `extract` implementations. All providers
return the same immutable `RemotePlaylist` / `RemoteTrack` records.
`PlaylistImporterRegistry` receives its adapters from `AudiopileApplication` and
routes both mixed-link shares and worker requests. Add a subclass and register
it in that composition root to extend provider support; the workflow stays unchanged.
YouTube URLs are recognized but have no registered playlist importer.

| Input | Adapter / transformation | Output |
|---|---|---|
| Public Amazon playlist | `AmazonPlaylistImporter` collects rendered virtual rows in an owned WebView. | Audiopile playlist and ordered tracks |
| Public Apple Music playlist | `AppleMusicPlaylistImporter` receives a `PlaylistPageReader`; `ApplePlaylistMetadata` selects the requested playlist's embedded server-data sections, excluding recommendations and rejecting known count mismatches. | The same Audiopile records |
| Public Spotify playlist | `SpotifyPlaylistImporter` reads the requested entity's base64 `initialState`, adapting V2/V3 metadata. A same-playlist embed expands a preview when its ordered prefix and count are consistent. | The same records, retaining the reported total and marking capped lists as partial |
| Canonical track | Existing catalog/tracker lookup, YouTube matching, bounded retry/download, ID3 and SAF publication. | MP3, tracker/catalog and M3U |

`songId`, title, artist, album, position, duration in seconds and source URL form
the provider-independent contract. Amazon IDs and portable schemas are unchanged;
Apple catalog IDs use `apple:` prefixes in the existing ID field. Spotify IDs
use `spotify:` followed by the lowercase hexadecimal encoding of the native ID's
ASCII bytes: this preserves Spotify's case-sensitive IDs through existing
case-folding Android/Python indexes. Native Spotify IDs remain in source URLs.
Provider IDs are not interchangeable recording IDs.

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

The [upstream Java usage guide](https://github.com/yausername/youtubedl-android#usage)
and the 0.18.1 Maven API define the adapter boundary. `YoutubeDLRequest.addOption`
adds **command-line options**; Python `YoutubeDL` dictionary settings are a
different interface. In particular, `final_ext` has no `--final-ext` CLI option.
Use `--extract-audio --audio-format mp3 --audio-quality 192K` for MP3 conversion.

| API | Application usage |
|---|---|
| `YoutubeDL.getInstance().init(context)` and `FFmpeg.getInstance().init(context)` | Lazy initialization inside the requested worker, before extraction/conversion |
| `YoutubeDLRequest(url)` and `addOption(name, value)` | Build documented yt-dlp CLI arguments, with nested retries disabled |
| `execute(request, processId, callback)` | Three-argument progress callback returns Kotlin `Unit.INSTANCE`; process IDs are owned by this adapter |
| `destroyProcessById(processId)` | Cancel only the active process belonging to the current job |
| `updateYoutubeDL(context, UpdateChannel._STABLE)` | Verify the current stable executable on first use; retain successful checks |

The SDK can throw `YoutubeDLException` before returning a response for nonzero
exits. Classify that error without inventing a numeric process code. Invalid
command options are terminal `invalid_input` failures. Native output remains in
owned private staging; SAF publication copies completed audio into the shared
Audiopile Music directory instead of targeting the system Downloads folder.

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
seeded from ID3; malformed JSON fails. ID3 standard/custom frames and filename
signatures are covered by synthetic cross-language fixtures. Playlist editing
never modifies audio tags.

The Android tracker is `data/downloaded.json`; its paths remain relative to
Music. On first access, `PortableAudioIndex` merges a legacy
`Music/downloaded.json` into it, with current data-folder entries winning path
conflicts. The data-folder write is staged and read back for verification before
the legacy file is removed. Invalid trackers and failed migrations preserve the
legacy file. ID3 discovery runs only when neither tracker exists.
The desktop downloader retains its Music-folder tracker location.

## Background and storage boundaries

Workers use foreground `dataSync` notifications and cancel only their own
extractor process. Amazon WebViews are created/destroyed on the main looper;
the waiting worker stays off-main-thread. Extraction and scrolling are bounded.
The default phone-visible location requires a SAF grant; the app does not
silently substitute private storage.

Per-run diagnostics contain outcomes and elapsed action/wall milliseconds, not
media, arguments or exception text. Records include the configured download
limit and peak concurrent native executions. The library retains at most 20 metrics
documents. Action spans are accumulated measurements, not additive wall time.

## Validation

`gradle :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` runs the Java
functional suite, packages the APK and checks Android API/resource usage.
Units fake network/process/storage effects and cover retries, resume,
cancellation, publication recovery, duplicate occurrences, matching, CSV
round-trips, Apple/Spotify metadata adaptation and completeness, real Spotify
adapter composition through the shared workflow, capped public imports, safe
tracker migration, provider routing, retry tile identity/
eligibility, bounded batch concurrency and ID3 metadata. They perform no live downloads.

`python -m unittest src.tests.test_id3_interop` verifies that Python Mutagen and
the download tracker consume a Java-generated synthetic ID3v2.3 fixture.
Java tests also consume the corresponding Mutagen-written fixture.

Live provider extraction, extractor updates, actual downloads and OEM background
limits require separate on-device acceptance checks. Compilation and offline
tests alone do not verify those integrations.
