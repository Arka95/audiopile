# Core development

[Core guide](README.md) | [Project development](../dev.readme.md) | [Back to Audiopile](../../README.md)

How core is organised, the rules its code follows, and how to extend and test it.

| Topic | Page |
|---|---|
| From a link to audio files, retries and several playlists | [Importing](importing.md) |
| Playlist rules, ID3 and other tags, filling missing details | [Playlists and audio tags](metadata.md) |
| Every file and column in a library | [Library data](library-data.md) |
| Building core and using it in another project | [Project development](../dev.readme.md#build) |

## Modules

| Module | Responsibility | Uses |
|---|---|---|
| `core` (`com.audiopile.core`) | Importing, downloading, tags, CSV and playlist files | Java, NewPipe Extractor, and `org.json` supplied by the program using core |
| `core-cli` (`com.audiopile.cli`) | Command-line program, and an example of using core with ordinary folders | `core`, `org.json`, `sqlite-jdbc` |

## Packages

| Package | Contains | May import |
|---|---|---|
| `model` | Simple values such as `ProviderTrack`, `StoredPlaylist` and `AudioSettings` | none |
| `interfaces` | What a program using core must supply, and `AudioPaths` for `../Music/` paths | `model` |
| `image` | Reading, resizing and writing cover pictures | none |
| `metadata` | Tags in M4A, MP3 and WebM files | `model` |
| `store` | `CsvPlaylistStore` and the blocked list | `model`, `interfaces` |
| `importing` | The import steps, retries, matching and timings | `model`, `interfaces`, `store` |
| `importing.providers.*` | One package each for Amazon, Apple, Spotify and YouTube | `model`, `interfaces`, `importing` |
| `downloader` | YouTube search and download, and M4A preparation | `model`, `interfaces`, `image`, `metadata`, `importing`, `importing.providers.youtube` |
| `library` | Audio and playlist files, and merge and rename rules | `model`, `interfaces`, `metadata`, `store`, `importing` |
| `enrichment` | Filling missing details | `interfaces`, `metadata`, `importing` |
| `staging` | Playlists held during a multi-playlist job | `model`, `interfaces` |
| `stats` | Performance statistics | `model`, `interfaces` |
| root | The jobs a program starts, such as `PlaylistImportJob` | any |

Two build checks protect this structure:

| Check | Fails when |
|---|---|
| `checkPackageDependencies` | A package imports one missing from its row. Change `core/build.gradle` and this table together |
| `checkPlatformNeutral` | `core` uses Android, JDBC or desktop graphics classes |

## Saved data

[The Audiopile folder and its data](library-data.md) explains every file and column.

The [entity relationship diagram](metadata.md#entity-relationship-diagram) shows how the saved files connect.

### Who owns the files

| Data | Owner | Rule |
|---|---|---|
| Playlist and song CSVs | `CsvPlaylistStore`, `StoreColumns`, `CsvCodec` | Kept in memory and written as whole files. If the second file cannot be written, the first is restored. Older files without newer columns still load |
| Blocked songs | `TrackBlacklist` | Applied before any download, including retries |
| M3U files | `M3uCodec`, `SafeTextReplacement` | Lines from other programs are kept |
| Audio records | `PortableAudioIndex` | Trusted without checking that files exist. A damaged file stops the import |

### Names that must stay

These names are in existing libraries, so changing one means converting everyone's files:

| Where | Names |
|---|---|
| Files | `amazonmusic.playlists.csv`, `all_songs.partial.csv`, `blacklisted.csv`, `downloaded.json` |
| CSV | Every column in the [data guide](library-data.md) |
| Audio tags | Every name in the [tag table](metadata.md#tags-in-audio-files) |
| `downloaded.json` | `path`, `song` and the names inside it |

## Extension points

### Add a provider

1. Add a `Provider` value in `model`.
2. Add a package under `importing/providers` with a class that recognises its links and an importer, usually extending
   `ProviderPlaylistImporter`.
3. Register the importer in `PlaylistImportJob.importers`.
4. Report `ImportFailure.sourceFormatChanged` when the page is recognised but cannot be read.
5. Add a test that reads a saved page.
6. Add its name and icon to the app.

### Use core on another platform

Implement these, using `core-cli` as the example:

| Interface | Needed for |
|---|---|
| `ILibraryRoot` | Reading and writing the library folder |
| `IBrowserSession` | Amazon Music only |
| `IStoreDatabases`, `ISqlDatabase` | Developer databases only |
| `LocalPlaylists.IFiles` | Merging and renaming playlists; `core-cli` has no example, see the app's `PlaylistActions` |

## Tests

Tests use saved pages and fakes, and no network. [Project development](../dev.readme.md#tests) has the command.

| Area | Start with |
|---|---|
| One import from start to finish, including retries | `ImportWorkflowTest` |
| Several playlists | `MultiPlaylistJobScenarios`, run without a database in `core` and with SQLite in `core-cli` |
| Desktop folder access | `HostAdaptersTest` |
| M4A preparation | `M4aRepackagerTest` |

For a real import, use the [command-line program](README.md#try-it-with-the-command-line) with a public playlist and an empty
folder.
