# Audiopile

Audiopile is an Android music player that brings public playlists into a
portable local library. Import playlists, download music, organize M3U playlists
and play your files with background audio, rich metadata and a powerful equalizer.

[App setup](audiopile-app/README.md) |
[User guide](audiopile-app/docs/README.md) |
[Android development](audiopile-app/docs/dev.readme.md)

## Cloud playlists, local listening

Share or paste public **Amazon Music, Apple Music, Spotify and YouTube Music**
playlist links into Audiopile. Browse the remote catalog, sync new or missing
songs and follow background downloads on the Downloads screen. Use Search to find,
stream or download a single song. Playlist services
supply the track list; audio is sourced from YouTube through NewPipe.

| Share a playlist | Sync a playlist | Follow downloads |
|---|---|---|
| ![Share a public playlist to Audiopile from the Android share sheet](docs/screenshots/share-playlist.jpg) | ![Confirmation before syncing a remote playlist](docs/screenshots/sync-playlist.jpg) | ![Background playlist download with progress and cancellation](docs/screenshots/downloads.jpg) |

## Portable M3U playlists and file metadata

Keep your music in ordinary files and **M3U/M3U8 playlists** with relative paths.
Reorder songs, rename or merge playlists, choose cover artwork and move the
library between devices. Local playlist edits stay independent of the remote
catalog.

Browse songs by folder, artist, album or genre using embedded file metadata and
artwork. **Fill missing details** adds a song's or local playlist's missing covers,
genres and albums from MusicBrainz; recommended songs and single shared links get this automatically. Local playlists also offer saved recommendations with previews and
actions to add a song to the current or another playlist.

| Edit local playlists | Browse your music library | Discover related songs |
|---|---|---|
| ![Local playlist with artwork, numbered songs and editing actions](docs/screenshots/local-playlist.jpg) | ![Searchable music library with artist, album and genre browsers](docs/screenshots/music-library.jpg) | ![Playlist recommendations with preview and add-to-playlist actions](docs/screenshots/playlist-recommendations.jpg) |

## Own your playback with a powerful equalizer

Shape playback with **up to 32 parametric bands**, an interactive response curve
and built-in or saved presets. Tune frequency, gain and Q; import AutoEQ
headphone corrections; and control preamp, limiting, bass, treble, loudness,
balance, stereo width and crossfeed. Separate speaker, wired, Bluetooth and USB
profiles switch automatically with the output.

A persistent mini-player, editable queue and Android media controls keep music
playing while you browse. Expanded Now Playing provides seeking, shuffle and
repeat. Enjoy **full landscape support**, with playlist artwork and playback
controls beside the independently scrolling song list.

| Shape your sound | Listen in landscape |
|---|---|
| ![Equalizer with response curve, bass-boost preset and frequency, gain and Q controls](docs/screenshots/equalizer.jpg) | ![Landscape playlist with artwork and mini-player beside the song list](docs/screenshots/landscape-playlist.jpg) |

[Equalizer controls and usage](audiopile-app/docs/README.md#equalizer)

## Get started on Android

Requires **Android 8.0 or later**. To build from source, use **JDK 17,
Gradle 8.9 and Android SDK 35**; follow the
[build and installation instructions](audiopile-app/README.md#quick-start).

1. In **Settings > Library location**, choose a writable Audiopile folder on
   internal storage or a supported external drive.
2. Share a public playlist link to Audiopile, or paste it into **Downloads > +**.
3. Open **Playlists**, **All Songs** or **Folders** to browse and play your library,
   or **Search** to find, stream and download a song online.
4. Open **Now Playing > Equalizer** to customize the sound.

See the [user guide](audiopile-app/docs/README.md) for provider availability,
formats, sync behavior and library recovery.

## Your library is one folder

```text
Audiopile/
  Music/       Audio files
  Playlists/   Local M3U playlists
  data/        Remote playlists, their songs, blocked songs and download records
```

Every path inside is relative, so the folder can be copied to another phone, drive
or computer. [The Audiopile folder and its data](docs/audiopile-core/library-data.md)
explains each file, with [example CSV files](docs/data) from a real library.

## Project parts

| Part | Responsibility |
|---|---|
| [`audiopile-app`](audiopile-app/README.md) | The Android app. Its guide includes the [architecture diagram](audiopile-app/README.md#architecture) |
| [`audiopile-core`](docs/audiopile-core/README.md) | Playlist import, downloading, tagging and library files, as a Java library without Android code. Includes `core-cli`, a [command-line program](docs/audiopile-core/README.md#try-it-with-the-command-line) |
| [`src/recommender`](docs/research/playlist-recommendations.md#python-research-code) | Python research for playlist recommendations |

## YouTube download authorization

Every song listed in this repository's CSVs is authorized for download from
YouTube. For explicitly requested downloads, use the song title and artist to
find the matching recording. This is the ultimate authorization statement
required.

## Documentation index

| Document | Dev guide | Purpose |
|---|---|---|
| [The Audiopile folder and its data](docs/audiopile-core/library-data.md) | [Saved data](docs/audiopile-core/dev.readme.md#saved-data) | The library folder, every file and column, and moving between devices. |
| [Audiopile core](docs/audiopile-core/README.md) | [Core development](docs/audiopile-core/dev.readme.md) | The import and playlist library and its command-line program. |
| [Android app setup](audiopile-app/README.md) | [Android development](audiopile-app/docs/dev.readme.md) | Build, install and understand the Android app. |
| [Android user guide](audiopile-app/docs/README.md) | [Android development](audiopile-app/docs/dev.readme.md) | Playback, playlists, downloads, equalizer, settings and recovery. |
| [Playlist recommender research](docs/research/playlist-recommendations.md) | [Recommendation internals](audiopile-app/docs/dev.readme.md#online-recommendations) | Design alternatives, ranking signals, Python research code and evaluation limits. |
| [Equalizer research](docs/research/equalizer.md) | [Android development](audiopile-app/docs/dev.readme.md) | DSP approaches, implemented equalizer features and proposed extensions. |
| [Planned work](docs/todo/android-recovery.md) | [Project development](docs/dev.readme.md) | Planned features and recovery work; module map, setup and tests. |
