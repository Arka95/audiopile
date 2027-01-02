# Audiopile core

[Back to Audiopile](../../README.md) | [Core development](dev.readme.md) | [Android app](../audiopile-app/README.md)

Core is a Java 17 library that turns a playlist or song link into tagged audio files and playlists in an ordinary folder.
The Android app and the [command-line program](#try-it-with-the-command-line) both use it.

| Guide | Explains |
|---|---|
| [The Audiopile folder and its data](library-data.md) | Every file and column, how they refer to each other, and moving a library. **Start here** |
| [Playlists and audio tags](metadata.md) | Entity relationship diagram, playlist, sync and merge rules, ID3 and other tags, and filling missing details |
| [Importing](importing.md) | How links are read and audio is downloaded, retries, and several playlists |
| [Core development](dev.readme.md) | Packages, adding a provider, and tests |

## What it does

| Input | Step and responsibility | Output |
|---|---|---|
| Spotify, Apple Music, Amazon Music or YouTube link | Read the playlist and save it with its new Tracks | Rows in the CSV files |
| Tracks without audio | Find each one on YouTube, download it and write its tags | Audio in `Music` |
| Downloaded Tracks | Add them to the local playlist | M3U file in `Playlists` |

## Vocabulary

| Term | Meaning |
|---|---|
| Audio | The sound file of one Track |
| Track | One playlist entry and its data: title, artist, provider ID and link, CoverArt link |
| CoverArt | The picture of a Track or a playlist |
| Store | The saved list of playlists and Tracks, kept as two CSV files in the library root |
| Library root | The folder that holds `Music`, `Playlists` and `data`; see [its structure](library-data.md#folder-structure) |
| Host | The application that embeds core and supplies the platform pieces |

## Use it from code

Create a job with the host's pieces and the options for this run, then call `run`. This imports one playlist:

```java
PlaylistImportJob.Host host = new PlaylistImportJob.Host(
        libraryRoot, storeDatabases,
        PlaylistImportJob.Host.NO_BROWSER, workDirectory);
PlaylistImportJob.Options options = new PlaylistImportJob.Options(
        audioSettings, 3, false);
ImportWorkflow.Report report = new PlaylistImportJob(host, options)
        .run(url, cancellation, progressListener, metricEvents::add);
```

| Host piece | Interface | Responsibility |
|---|---|---|
| Library folder | `ILibraryRoot` | Read and write the `Music`, `Playlists` and `data` files |
| Store databases | `IStoreDatabases` and `ISqlDatabase` | Open the import-staging and performance-stats SQLite databases and run SQL (only needed when a developer option is on) |
| Browser | `IBrowserSession.IFactory` | Render Amazon Music pages; pass `Host.NO_BROWSER` to reject Amazon links |
| Work folder | `File` | Temporary files for downloads |

| Job | What it does |
|---|---|
| `PlaylistImportJob` | Imports or syncs one playlist |
| `MultiPlaylistImportJob` | Imports [several playlists](importing.md#several-playlists) and downloads a shared Track once |
| `AudioImportJob` | Imports a link to one song, or returns the file already in the library. Playlists stay unchanged |
| `EnrichmentJob` | [Fills missing details](metadata.md#fill-missing-details) of audio in the library |

`core-cli` contains complete examples of the host pieces for a desktop.

To add core to your own project, from source or as a jar, follow
[Use core in another project](../dev.readme.md#use-core-in-another-project).

## Try it with the command line

Build the command-line program from the `audiopile-core` folder. This compiles `core` and `core-cli` and creates a
runnable script:

```
gradle :core-cli:installDist
```

Run an import. This reads the playlist, downloads its Audio into the `Audiopile` folder and publishes the M3U file:

```
core-cli\build\install\core-cli\bin\core-cli.bat import <playlist-url> --root .\Audiopile
```

| Option | Meaning |
|---|---|
| `--root <folder>` | Library folder (required) |
| `--format m4a\|webm` | Audio file format |
| `--bitrate <number>` | Audio bitrate in kbit/s; must be one of the supported values |
| `--parallel <number>` | Number of Tracks downloaded at the same time |
| `--cover-art` | Embed CoverArt in the Audio file |
| `--retry-only` | Skip the provider and retry only the Tracks that failed before |
| `--verbose` | Print progress for every Track |
| `--state-dir <folder>` | Folder for the Store databases and saved state; default `~/.audiopile-cli` |

Amazon Music links are rejected by the command-line program because it provides no browser. Import them in the Android
app; the library folder can then be used on either.

Import several playlists as one job. Links can be given on the command line, read from a text file (one link per
line; blank lines and lines starting with `#` are ignored), or both:

```
core-cli\build\install\core-cli\bin\core-cli.bat import-many <url> <url> --file links.txt --root .\Audiopile --database-staging --record-performance
```

`import-many` takes the same options as `import` except `--retry-only`, plus:

| Option | Meaning |
|---|---|
| `--file <links.txt>` | Read playlist links from a text file |
| `--database-staging` | Keep parsed playlists in the `import-staging` database instead of in memory |
| `--record-performance` | Record job and download timings in the `performance-stats` database for 7 days |

It prints the status, one line per playlist and the totals, and exits with 0 only when the job is `COMPLETED`.
Both [databases](importing.md#developer-databases) are created in `--state-dir`.
