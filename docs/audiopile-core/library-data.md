# The Audiopile folder and its data

An Audiopile library is one ordinary folder that holds the music, the playlists and everything Audiopile knows about them.

Related documents: [project README](../../README.md) | [core guide](README.md) | [core developer guide](dev.readme.md)

## Plug and play from any storage

The library is a convention: fixed folder names, CSV files and relative paths. Any storage that follows it is a complete
library. Keep `Audiopile` on a USB (OTG) drive, plug it into another phone, choose the folder in
**Settings > Library location**, and its playlists, songs and sync history are there without an import or conversion.

| Choice | What it makes possible |
|---|---|
| Fixed `Music`, `Playlists` and `data` folders | Audiopile finds everything once you choose the folder, and creates any folder that is missing |
| CSV files for playlists and songs | The data travels with the music, needs no database or server, and opens in any spreadsheet or text editor |
| M3U playlists and tags inside the audio | Other players can use the same drive |
| Paths relative to the folder | Nothing changes when the drive gets another name or letter |

The app and the [command-line program](README.md#try-it-with-the-command-line) follow the same convention, so a library filled
on a computer plays on the phone. The storage must be writable. Use a library from one device at a time, because two devices
writing to it can overwrite each other's changes.

## Folder structure

```text
Audiopile/
  Music/                         Audio files, optionally in subfolders
  Playlists/                     Local playlists, one .m3u or .m3u8 file each
  data/
    amazonmusic.playlists.csv    Remote playlists from every provider
    all_songs.partial.csv        The songs of each remote playlist
    blacklisted.csv              Songs that must not be downloaded again
    downloaded.json              Which song each audio file contains
```

`amazonmusic.playlists.csv` and `all_songs.partial.csv` keep their original names. They hold playlists from all
providers, and the song file is the complete list.

A **remote playlist** belongs to a provider such as Amazon Music and is a row in the CSV files. A **local playlist** is
an M3U file you can edit. The app's settings, chosen playlist covers and search index stay in the app, outside this
folder.

### Example files

[`docs/data`](../data) holds the CSV files of a real library from 2 January 2027: 43 remote playlists, their 1,633 songs and
7 blocked songs.

## How the files connect

The [entity relationship diagram](metadata.md#entity-relationship-diagram) shows these links as a picture.

| From | Link | To |
|---|---|---|
| Song row | `playlist_url` | The remote playlist row with the same `playlist_url` |
| Remote playlist row | `local_playlist` | The file with that name in `Playlists` |
| Song row | `local_path` | The audio file in `Music` |
| Local playlist entry | Relative path | The audio file in `Music` |
| `downloaded.json` record | `path` | The audio file in `Music` |
| `blacklisted.csv` row | `song_id`, or title and artist | Every matching song, in any playlist |

Example: the remote playlist `VIBES2` has `local_playlist` set to `VIBES`. Its new songs are therefore added to
`Playlists/VIBES.m3u`, together with the songs of the remote playlist `VIBES`.

One audio file can serve many playlists. In the example files,
`../Music/SUICIDAL-IDOL - ecstacy (slowed) [lLxAbevUyIQ] [c4d2d1db8b31].mp3` appears in five song rows, one for each
playlist that contains the song.

### What a sync reads and writes

| Input | Step and responsibility | Output |
|---|---|---|
| Playlist link, `amazonmusic.playlists.csv` | Read the playlist from its provider | Updated playlist row |
| Provider's songs, `blacklisted.csv` | Add songs that are new and not blocked | New rows in `all_songs.partial.csv` |
| Song rows, `downloaded.json` | Reuse the audio that exists and download the rest | Files in `Music`, records in `downloaded.json`, song status |
| Downloaded songs, `local_playlist` | Add the new songs to the end of the local playlist, or create it when its file is missing | `Playlists/<name>.m3u`, `published` and `last_synced_at` |

## Remote playlists: `amazonmusic.playlists.csv`

One row per remote playlist. `playlist_name` and `playlist_url` are required columns.

| Column | Meaning | Example |
|---|---|---|
| `playlist_name` | Name at the provider | `VIBES2` |
| `playlist_url` | Link to the playlist; identifies the row | `https://music.amazon.in/user-playlists/92d3…` |
| `count_verified` | `true` when the number of songs read matched the provider's count | `true` |
| `expected_count` | Number of songs the provider reported, `-1` when unknown | `25` |
| `updated_at` | Last change of this row | `1798867302646` |
| `playlist_type` | Provider: `AMAZON`, `APPLE`, `SPOTIFY` or `YOUTUBE`; worked out from the link when blank | `AMAZON` |
| `last_synced_at` | Last sync in which every song succeeded, `0` if never | `1798867308544` |
| `local_playlist` | Name of the local playlist that receives its songs; the remote name when blank | `VIBES` |

Times are milliseconds since 1 January 1970 UTC. Renaming or merging a local playlist updates `local_playlist`.

## Songs: `all_songs.partial.csv`

One row per song per playlist. `song_title` and `playlist_url` are required columns.

**The song**

| Column | Meaning | Example |
|---|---|---|
| `song_id` | The provider's ID. Amazon IDs are plain; others start with the provider name | `B00D7FI8EA`, `apple:6812476962` |
| `song_title`, `artist_name`, `album_name` | Names from the provider | `Rondo Alla Turca (Piano)` |
| `album_artist`, `genre` | Filled when the provider supplies them | `Various Artists`, `Soundtrack` |
| `duration` | Minutes and seconds, blank when unknown | `03:35` |
| `song_url` | The song's page at the provider | `https://music.amazon.in/tracks/B00D7FI8EA` |
| `artwork_url`, `playlist_artwork_url` | Pictures of the song and the playlist | |

**Its place in the playlist**

| Column | Meaning | Example |
|---|---|---|
| `playlist_name`, `playlist_url` | The remote playlist. The name is repeated so the file can be read alone | `Back To Europe` |
| `playlist_position` | Position in the remote playlist | `1` |
| `source_profile` | Link the song was imported under, normally the same as `playlist_url` | |
| `song_key` | Identifies this row; the number after `:` counts repeats of the song in the playlist. Created when blank | `8e737ee6…:1` |

**Its download**

| Column | Meaning | Example |
|---|---|---|
| `status` | `pending`, `downloaded` or `failed` | `downloaded` |
| `local_path` | The audio file, written as a playlist would refer to it; blank until downloaded | `../Music/Rondo Alla Turca (Piano) [e11ylXxhHoE] [989bf6795857].mp3` |
| `youtube_url` | Where the audio came from | `https://www.youtube.com/watch?v=e11ylXxhHoE` |
| `published` | `true` once the song was added to the local playlist. Sync does not add it again, so songs you removed stay out | `true` |
| `error_code` | Why the download failed | `no_match` |
| `return_code` | Code reported with the result: `0` for success, `-1` when there is none | `0` |
| `attempts`, `attempt_run_id` | Download attempts in the latest run, and the ID of that run. `0` attempts means existing audio was reused | `1` |

## Blocked songs: `blacklisted.csv`

One row per song, with the columns `song_id`, `song_title` and `artist_name`. Deleting a song with **Prevent future
downloads** checked adds a row, and removing the row allows the song again. A row without an ID blocks by title and artist.

## Downloaded audio: `downloaded.json`

A list with one record per audio file. It lets an import reuse audio instead of downloading it again. `path` is relative
to `Music`.

```json
[
  {
    "path": "Rondo Alla Turca (Piano) [e11ylXxhHoE] [989bf6795857].mp3",
    "song": {
      "title": "Rondo Alla Turca (Piano)",
      "artist": "The Mozart Studio Ensemble",
      "album": "Dining with Mozart",
      "song_id": "B00D7FI8EA",
      "youtube_url": "https://www.youtube.com/watch?v=e11ylXxhHoE",
      "duration_seconds": 215
    }
  }
]
```

Each import also reads the tags of audio in `Music` that has no record and adds it, so files copied into the folder are
found. Existing records are trusted without checking that the file is still there. Older libraries kept this file in
`Music`; the next import merges it into `data` and removes the old copy.

## Local playlists: `Playlists/*.m3u`

Playlists are standard M3U files placed directly in `Playlists`, with one extra line for each synced song:

```m3u
#EXTM3U
#AUDIOPILE-KEY:8e737ee6b376fe591055af0dd00566a17e0b35ad108a7be1f8985a4e958a0be5:1
#EXTINF:215,The Mozart Studio Ensemble - Rondo Alla Turca (Piano)
../Music/Rondo Alla Turca (Piano) [e11ylXxhHoE] [989bf6795857].mp3
```

`#AUDIOPILE-KEY` is the `song_key` the entry came from, so an interrupted sync does not add it twice. Songs you add yourself
have none. Other players ignore the line, and Audiopile keeps the lines other programs write.

## Audio names: `Music`

A downloaded file is named `<title> [<YouTube ID>] [<signature>].<extension>`. The signature is 12 characters calculated
from the title, artist, album and song ID, so different songs with the same title get different files. Audio you add
yourself can have any name and can be in subfolders.

## Working on any filesystem

These rules keep a library valid on Android, Windows, Linux and macOS, whatever format the drive uses:

| Rule | Reason |
|---|---|
| Keep `Music`, `Playlists` and `data` beside each other | Playlists reach audio through `../Music/` |
| Paths are relative and use `/` | The same text works on Android, Windows, Linux and macOS |
| A path must stay inside `Music` | Playlist or CSV content cannot reach other files on the device |
| `local_playlist` holds a name, without a folder or extension | The file is found as `<name>.m3u`, then `<name>.m3u8`, in any library |
| Names avoid `< > : " / \ \| ? *` and control characters. Downloads and new remote playlists use `_` in their place | Windows, exFAT and FAT drives reject them |
| A playlist name you enter has at most 100 characters and no leading dot; reserved Windows names such as `CON` get a leading `_` when a sync creates the file | The name is valid everywhere |
| Playlist names that differ only in letter case count as the same playlist | Some filesystems treat them as one file |
| Text is UTF-8. CSV files are written with a byte-order mark and Windows line endings; files without them are read too | Names in every script survive, and spreadsheets recognise the encoding |

Two limits matter when copying to another filesystem:

- **Letter case:** Linux and some drives treat `Song.mp3` and `song.mp3` as different files, so keep names unchanged.
- **Long names:** most filesystems allow 255 characters, but Linux and Android count 255 bytes. Hindi and Japanese letters
  take three bytes each.

### Safe writing

Files are written under a temporary name and then replace the old one, so an interrupted write leaves a complete old or new
file. Names such as `.download-….part` and `.audiopile-previous-…` are these temporary files and backups.

A program that supplies the library folder on another platform implements `ILibraryRoot`; see
[Extension points](dev.readme.md#extension-points). `core-cli` has an implementation for ordinary folders.

## Editing the files yourself

Finish or cancel downloads first, because Audiopile rewrites whole files and would undo your change.

| Change | Result |
|---|---|
| Change `local_playlist` | New songs go to that local playlist, which is created if it does not exist |
| Add a playlist row with a name and link, leaving the other cells empty | The playlist appears under Remote Playlists and its songs arrive at the next sync |

Every row needs the same number of cells as the header. Extra columns are accepted but removed at the next write. A
missing required column, a repeated header or a repeated `song_key` stops the sync and leaves the files unchanged.

Spreadsheet programs can turn `03:35` into a time of day and long numbers into `1.79887E+12`. Import every column as
text, or use a text editor.

### If a file is lost

| Missing | Effect |
|---|---|
| `amazonmusic.playlists.csv` and `all_songs.partial.csv` | Remote playlists are gone until you import their links again. Music and local playlists stay, and existing audio is reused |
| `downloaded.json` | Rebuilt from audio tags and the song list at the next import |
| A file in `Playlists` | Recreated at the next sync when a remote playlist belongs to it |
| A file in `Music` | Its entries stay but do not play. Put the file back from a copy: Audiopile does not notice that it is missing, so a sync does not download it again. [Recovery is planned](../todo/planned-work.md#recovery) |
