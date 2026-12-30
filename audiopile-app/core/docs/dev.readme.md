# Audiopile core: developer guide

Internals of the `core` library: package ownership, dependency rules, extension points, saved names and testing.
Product description and usage are in the [core guide](README.md).

Related documents: [project README](../../../README.md) | [core guide](README.md) |
[Android development](../../docs/dev.readme.md)

## Modules and setup

| Module | Responsibility | Dependencies |
|---|---|---|
| `core` (`com.audiopile.core`) | Import, download, tagging, Store and library logic | Java standard library only; `org.json` is `compileOnly` (the host supplies it); NewPipeExtractor is an `api` dependency |
| `core-cli` (`com.audiopile.cli`) | Desktop program and reference host adapters (NIO files, JDBC SQLite) | `core`, `org.json`, `sqlite-jdbc` |
| `app` | Android application; it does not use `core` yet | Android SDK |

Prerequisites: JDK 17 and Gradle 8.9 (no wrapper). The Android SDK is needed only for `:app` tasks.

## Package ownership

| Package | Owns | May import |
|---|---|---|
| `model` | Immutable value types: `ProviderTrack`, `ProviderPlaylist`, `StoredTrack`, `StoredPlaylist`, `PlaylistDocument`, `AudioSettings`, `AudioFormat`, `StableIds` | none |
| `interfaces` | Contracts the host or an engine implements (all prefixed `I`) and `AudioPaths`, the single owner of the `../Music/<folder>/<file>` path form | `model` |
| `image` | Pure-Java JPEG and PNG decoding, scaling and JPEG encoding behind `CoverArtResizer` (256x256, JPEG quality 85, at most 128 KB) | none |
| `metadata` | Reading and writing tags in M4A, MP3 and WebM files | `model` |
| `store` | `CsvPlaylistStore`, `SqlitePlaylistStore`, change tracking, merge, blacklist, portable export and the drive-store refresh | `model`, `interfaces` |
| `importing` | `ImportWorkflow` and its three actions, provider registry, page reader, matching, retry, metrics | `model`, `interfaces`, `store` |
| `importing.providers.*` | One importer per provider: `amazon`, `apple`, `spotify`, `youtube` | `model`, `interfaces`, `importing` |
| `downloader` | YouTube search and download through NewPipe, HTTP download, CoverArt download, the M4A repackager | `model`, `interfaces`, `image`, `metadata`, `importing`, `importing.providers.youtube` |
| `library` | `ImportLibrary` (Audio and M3U files), `PortableAudioIndex`, M3U encoding, playlist names | `model`, `interfaces`, `metadata`, `store`, `importing` |
| root | `PlaylistImportJob`, the facade that wires everything together | any |

`checkPackageDependencies` fails the build when a package imports one that is not in its row above, which keeps the
package graph free of cycles. Update the table in `core\build.gradle` and in this guide together when the layering
changes. `checkPlatformNeutral` fails the build on any `android.`, `androidx.`, `java.sql.`, `javax.imageio.` or
`java.awt.` import in `core`.

## Run flow

| Input | Step and responsibility | Output |
|---|---|---|
| `Host`, `Options`, playlist link | `PlaylistImportJob.run` opens the Store (for SQLite, first reconciling it with the portable playlist files through `DriveStoreRefresh`) and builds the downloader factory, `ImportLibrary` and `ImportWorkflow` | A configured workflow |
| Link | `ImportPlaylistAction`: provider importer reads the playlist; the Store gets the playlist and new Tracks; blacklisted Tracks are removed | `Prepared` stage |
| `Prepared` stage | `DownloadAudioAction`: Tracks with the same identity are grouped, groups download in bounded parallel batches, each outcome is saved to the Store at once | `Downloaded` stage |
| `Downloaded` stage | `PublishPlaylistsAction` (runs in a `finally`): writes the M3U document, marks Tracks published, stamps the sync time on full success, exports Store metadata | `ImportWorkflow.Report` |

A concurrent import into the same library root is serialised by one lock per `ILibraryRoot.id()` in
`PlaylistImportJob`. A failed portable export after a successful run rolls the sync time back; a failure in the run
itself stays the primary exception and the export failure is attached as suppressed.

## Extension points

- **Add a provider.** Add `importing/providers/<name>` with an importer implementing `IPlaylistImporter` (usually by
  extending `ProviderPlaylistImporter`) and a links class that recognises the URL, register it in
  `PlaylistImportJob.importers`, and add a `Provider` value in `model`. Add a provider test that reads a saved page
  fixture so no network is used.
- **Add a host.** Implement `ILibraryRoot`, `IStoreDatabases`/`ISqlDatabase`, `IStateStore`, `IBrowserSession` (only
  if Amazon Music is needed) and, for text files, `ITextFiles`. Follow the `core-cli` adapters.
- **Add a Store backend.** Implement `IPlaylistStore` and add it to `PlaylistStores.Backend`.

## Saved names

These names are stored in user data and in files shared with the desktop companion, so they keep their older wording
even though the code says Track and CoverArt. Do not rename them without a data migration.

| Kind | Names |
|---|---|
| CSV headers | `song_id`, `song_title`, `song_url`, `song_key`, `artwork_url`, `playlist_artwork_url` |
| SQLite | table `songs` and its columns; database file prefix `catalog-` |
| Files | `all_songs.partial.csv`, `amazonmusic.playlists.csv` |
| Audio tags | `song_id` (custom tag in MP3 and M4A files), `SONG_ID` (WebM) |
| JSON | the `song` key in the downloaded-Audio index; Apple `kind` value `song` |

## Failure codes

`ImportFailure.Code` values reach the host through `ImportFailure`. The three portable-Store codes are
`DRIVE_STORE_INVALID` (the portable files cannot be read), `DRIVE_STORE_CHANGED` (they changed outside the app) and
`DRIVE_STORE_CONFLICT` (they diverged from the device Store).

## Testing

- Tests live with their module: `core\src\test` and `core-cli\src\test`, in the same package as the class under test.
- They use fakes for the library root, Store databases, browser, downloader and provider pages; no test uses the
  network or needs a device.
- `ImportWorkflowTest` covers the three-step run end to end with fake adapters; `HostAdaptersTest` and
  `PlaylistImportJobTest` cover the `core-cli` adapters and the facade.
- `M4aRepackagerTest` repackages a generated fragmented M4A; image tests use generated JPEG and PNG data.
- Run everything with `gradle :core:test :core-cli:test :core:checkPlatformNeutral :core:checkPackageDependencies`.
  Test reports are written to `core\build\test-results\test` and `core-cli\build\test-results\test`.
- A real import is a manual check: run `core-cli import <playlist-url> --root <folder>` against a public playlist.
  Some YouTube videos refuse download (`access_denied`); those Tracks are reported as failed and can be retried with
  `--retry-only`.
