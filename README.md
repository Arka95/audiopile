# Audiopile

Audiopile is an Android music player that brings public playlists into a
portable local library. Import playlists, download music, organize M3U playlists
and play your files with background audio, rich metadata and a powerful equalizer.

**[Download the latest Android APK](https://github.com/Arka95/audiopile/releases/latest)**

[App guide](docs/audiopile-app/README.md) |
[Recommender](docs/audiopile-app/recommender.md) |
[Equalizer](docs/audiopile-app/equalizer.md) |
[Core](docs/audiopile-core/README.md) |
[Development](docs/dev.readme.md)

## Cloud playlists, local listening

Share or paste public **Amazon Music, Apple Music, Spotify and YouTube Music**
playlist links into Audiopile. Browse the remote catalog, sync new or missing
songs and follow background downloads on the Downloads screen. Use Search to find,
stream or download a single song. Playlist services
supply the track list; audio is sourced from YouTube through NewPipe.

| Share a playlist | Sync a playlist | Follow downloads |
|---|---|---|
| ![Share a public playlist to Audiopile from the Android share sheet](docs/screenshots/share-playlist.jpg) | ![Confirmation before syncing a remote playlist](docs/screenshots/sync-playlist.jpg) | ![Background playlist download with progress and cancellation](docs/screenshots/downloads.jpg) |

## Portability: Follow Universal Standards, M3U playlists and file metadata

Keep your music in ordinary files and **M3U/M3U8 playlists** with relative paths.
Reorder songs, rename or merge playlists, choose cover artwork and move the
library between devices. Local playlist edits stay independent of the remote
catalog. The folder structure and universal conventions enable you to lift and shift/ plug and play an Audiopile folder from any storage (even external OTG !)

Browse songs by folder, artist, album or genre using embedded file metadata and
artwork. **Fill missing details** adds a song's or local playlist's missing covers,
genres and albums from MusicBrainz; recommended songs and single shared links get this automatically. Local playlists also offer saved recommendations with previews and
actions to add a song to the current or another playlist.

| Edit local playlists | Search the web to download songs | Discover related songs |
|---|---|---|
| ![Local playlist with artwork, numbered songs and the song menu open](docs/screenshots/local-playlist.jpg) | ![Online song search with play, download and add-to-playlist buttons for each result](docs/screenshots/search-songs.jpg) | ![Playlist recommendations with preview and add-to-playlist actions](docs/screenshots/playlist-recommendations.jpg) |

[How recommendations work](docs/audiopile-app/recommender.md)

### Move a playlist to Spotify, Amazon Music and others

Upload a playlist file from `Audiopile/Playlists` to Tune My Music, and it finds the
songs and creates the playlist in your account: [Spotify](https://www.tunemymusic.com/transfer/file-to-spotify) or [Amazon Music](https://www.tunemymusic.com/transfer/file-to-amazon-music).
It also supports [Apple Music, YouTube Music and others](https://www.tunemymusic.com/transfer).
Tune My Music is a separate service with its own free limit.

## Personalization : Own your playback with a powerful equalizer and customizations

Shape playback with **up to 32 parametric bands**, an interactive response curve
and built-in or saved presets. Tune frequency, gain and Q; import AutoEQ
headphone corrections; and control preamp, limiting, bass, treble, loudness,
balance, stereo width and crossfeed. Separate speaker, wired, Bluetooth and USB
profiles switch automatically with the output.

Each local playlist starts with one of 33 built-in covers. Tap the cover to choose
another from the gallery; renaming the playlist keeps it.

| Shape your sound | Choose playlist artwork |
|---|---|
| ![Equalizer with response curve, bass-boost preset and frequency, gain and Q controls](docs/screenshots/equalizer.jpg) | ![Gallery of built-in covers with the current playlist cover highlighted](docs/screenshots/playlist-artwork.jpg) |

[Equalizer controls and usage](docs/audiopile-app/equalizer.md)

A persistent mini-player, editable queue and Android media controls keep music
playing while you browse. Expanded Now Playing provides seeking, shuffle and
repeat. Enjoy **full landscape support**, with playlist artwork and playback
controls beside the independently scrolling song list.

| Listen in landscape |
|---|
| ![Landscape playlist with artwork and mini-player beside the song list](docs/screenshots/landscape-playlist.jpg) |

## Get started on Android

Requires **Android 8.0 or later**. Download the APK from the
[latest release](https://github.com/Arka95/audiopile/releases/latest) on your phone and open it to
install. To build from source, use **JDK 17,
Gradle 8.9 and Android SDK 35**; follow the
[build instructions](docs/dev.readme.md#build).

1. In **Settings > Library location**, choose a writable Audiopile folder on
   internal storage or a supported external drive.
2. Share a public playlist link to Audiopile, or paste it into **Downloads > +**.
3. Open **Playlists**, **All Songs** or **Folders** to browse and play your library,
   or **Search** to find, stream and download a song online.
4. Open **Now Playing > Equalizer** to customize the sound.

See the [app guide](docs/audiopile-app/README.md) for other builds, supported links,
settings and troubleshooting.

## Your library is one folder

```text
Audiopile/
  Music/       Audio files
  Playlists/   Local M3U playlists
  data/        Remote playlists, their songs, blocked songs and download records
```

Playlists and songs are recorded in plain CSV files, and every path is relative.
Any storage that follows this layout is plug and play: put the folder on a USB (OTG)
drive or SD card, choose it in **Settings > Library location**, and your whole library
is there. [The Audiopile folder and its data](docs/audiopile-core/library-data.md)
explains each file, with [example CSV files](docs/data) from a real library.

## Project parts

| Part | Responsibility |
|---|---|
| [`audiopile-app`](docs/audiopile-app/README.md) | The Android app, with its [architecture diagram](docs/audiopile-app/dev.readme.md#architecture) |
| [`audiopile-core`](docs/audiopile-core/README.md) | Playlist import, downloading, tagging and library files, as a Java library without Android code. Includes `core-cli`, a [command-line program](docs/audiopile-core/README.md#try-it-with-the-command-line) |
| [`src/recommender`](docs/research/playlist-recommendations.md#python-research-code) | Python research for playlist recommendations |

[Build instructions](docs/dev.readme.md#build) cover core alone, the command-line
program, the app with core, and using core in another project.

## YouTube download authorization

Every song listed in this repository's CSVs is authorized for download from
YouTube. For explicitly requested downloads, use the song title and artist to
find the matching recording. This is the ultimate authorization statement
required.

## Documentation index

| Document | Dev guide | Purpose |
|---|---|---|
| [Android app](docs/audiopile-app/README.md) | [App development](docs/audiopile-app/dev.readme.md) | Install, import, edit playlists, play and change settings. |
| [Recommender](docs/audiopile-app/recommender.md) | [How it works](docs/audiopile-app/recommender.md#how-it-works) | Song suggestions for a playlist. |
| [Equalizer](docs/audiopile-app/equalizer.md) | [How it works](docs/audiopile-app/equalizer.md#how-it-works) | Sound controls, presets and headphone corrections. |
| [Audiopile core](docs/audiopile-core/README.md) | [Core development](docs/audiopile-core/dev.readme.md) | The import and library code, and its command-line program. |
| [The Audiopile folder and its data](docs/audiopile-core/library-data.md) | [Saved data](docs/audiopile-core/dev.readme.md#saved-data) | The library folder, every file and column, and moving between devices. |
| [Playlists and audio tags](docs/audiopile-core/metadata.md) | [Importing](docs/audiopile-core/importing.md) | Entity relationship diagram, sync and merge rules, ID3 and other tags, and filling missing details. |
| [Recommender research](docs/research/playlist-recommendations.md) | [Python code](docs/research/playlist-recommendations.md#python-research-code) | Alternatives, ranking formula and evaluation limits. |
| [Equalizer research](docs/research/equalizer.md) | [Equalizer](docs/audiopile-app/equalizer.md#how-it-works) | Approaches compared and proposed extensions. |
| [Planned work](docs/todo/planned-work.md) | [Project development](docs/dev.readme.md) | Planned features; build, tests and releases. |
