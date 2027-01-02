# Playlists and audio tags

[Core guide](README.md) | [Core development](dev.readme.md) | [Library data](library-data.md)

Audiopile keeps information about music in two places: playlists say which songs belong together, and tags inside each audio
file say what the song is. This page shows how they connect, the rules for both, and how missing tags are filled.

## Entity relationship diagram

```mermaid
erDiagram
    REMOTE_PLAYLIST ||--o{ SONG : "has, by playlist_url"
    LOCAL_PLAYLIST |o--o{ REMOTE_PLAYLIST : "receives songs of, by local_playlist"
    LOCAL_PLAYLIST ||--o{ PLAYLIST_ENTRY : "lists in order"
    SONG |o--o{ PLAYLIST_ENTRY : "was added as, by song_key"
    AUDIO_FILE |o--o{ SONG : "is the audio of, by local_path"
    AUDIO_FILE |o--o{ PLAYLIST_ENTRY : "is played by, by path"
    AUDIO_FILE |o--o{ AUDIO_RECORD : "is described by, by path"
    BLOCKED_SONG }o--o{ SONG : "prevents download of"

    REMOTE_PLAYLIST {
        text playlist_url PK
        text playlist_name
        text local_playlist FK "file name in Playlists"
        number last_synced_at
    }
    SONG {
        text song_key PK "one place in one playlist"
        text playlist_url FK
        text song_id "provider's ID, can repeat"
        text song_title
        text local_path FK "blank until downloaded"
        text status
        boolean published
    }
    LOCAL_PLAYLIST {
        text file_name PK
    }
    PLAYLIST_ENTRY {
        text audio_path FK
        text audiopile_key FK "blank if you added it"
    }
    AUDIO_FILE {
        text path PK "inside Music"
        text song_id_tag
    }
    AUDIO_RECORD {
        text path FK
        text song_id
        text youtube_url
    }
    BLOCKED_SONG {
        text song_id "can be blank"
        text song_title
        text artist_name
    }
```

**How to read:** `||` is exactly one, `|o` is none or one, and `o{` is any number. Only columns that connect files or control a
sync are shown.

| Entity | Stored in |
|---|---|
| `REMOTE_PLAYLIST` | `data/amazonmusic.playlists.csv` |
| `SONG` | `data/all_songs.partial.csv` |
| `BLOCKED_SONG` | `data/blacklisted.csv`, matched by ID or by title and artist |
| `AUDIO_RECORD` | `data/downloaded.json` |
| `LOCAL_PLAYLIST`, `PLAYLIST_ENTRY` | `Playlists/*.m3u` |
| `AUDIO_FILE` | `Music` |

Files hold these links as text, so nothing enforces them the way a database would:

- A song row whose playlist row is missing gets one when the files are loaded. A repeated `song_key` stops the sync.
- Links to audio can point to a file that was deleted.
- A playlist entry stays when its song row is removed with the remote playlist.

**Backed by:** [`StoreColumns`](../../audiopile-core/core/src/main/java/com/audiopile/core/store/StoreColumns.java), [`CsvPlaylistStore`](../../audiopile-core/core/src/main/java/com/audiopile/core/store/CsvPlaylistStore.java),
[`TrackBlacklist`](../../audiopile-core/core/src/main/java/com/audiopile/core/store/TrackBlacklist.java), [`M3uCodec`](../../audiopile-core/core/src/main/java/com/audiopile/core/library/M3uCodec.java) and
[`PortableAudioIndex`](../../audiopile-core/core/src/main/java/com/audiopile/core/library/PortableAudioIndex.java).

## Playlists

| Kind | What it is | Stored in |
|---|---|---|
| **Remote playlist** | A playlist at a provider, including songs not downloaded yet | The [CSV files](library-data.md#remote-playlists-amazonmusicplaylistscsv) |
| **Local playlist** | A playlist you can edit and play in any player | An [M3U file](library-data.md#local-playlists-playlistsm3u) in `Playlists` |

Importing a link creates both. The remote playlist's `local_playlist` names the local playlist that receives its new songs,
and several remote playlists can share one. Editing a local playlist never changes a remote one.

### What sync does to a local playlist

| Situation | Result |
|---|---|
| The provider has new songs | They are added to the end. Your order is kept |
| The provider removed a song | It stays, with its audio. A refresh removes it from the remote playlist only, when the provider's full list could be read |
| You removed a song | It stays out, because its row is marked `published` |
| The playlist already has the song, even as another file | It is not added again |
| You renamed or merged the playlist | New songs go to the renamed or merged playlist |
| You deleted the playlist | It is created again with every downloaded song of its remote playlists. Delete those too to stop this |
| The song is blocked | It is not downloaded |

**When two entries are the same song:** they use the same file, or they have the same title ignoring text in brackets, a length
within two seconds and an artist in common, or no artist named in one of them. Sync and merge both use this rule, in `PlaylistPublication`.

### Merge and rename

`LocalPlaylists` holds the rules for merging and renaming.

| Input | Step and responsibility | Output |
|---|---|---|
| Two local playlists | Keep the target as it is and add the songs it does not have to the end | Combined list |
| Remote playlists of the source | Change their `local_playlist` to the target | Updated rows |
| Combined list | Save the target, then delete the source. The audio stays | One playlist |

Renaming changes the file, then the `local_playlist` of its remote playlists. If a step fails, the links to the remote
playlists are put back, so the change can be tried again.

The program using core supplies the file access (`LocalPlaylists.IFiles`) and prevents imports at the same time.

### Lines from other players

`M3uCodec` keeps comments and lines it does not know when Audiopile edits a playlist. Lines before the first song belong to
the playlist, and lines before a later song belong to that song.

## Tags in audio files

Each downloaded file carries its own details, so it stays recognisable in other players and after moving the library.

| Detail | MP3 (ID3v2) | M4A | WebM |
|---|---|---|---|
| Title | `TIT2` | `©nam` | `TITLE` |
| Artist | `TPE1` | `©ART` | `ARTIST` |
| Album | `TALB` | `©alb` | `ALBUM` |
| Album artist | `TPE2` | `aART` | `ALBUM_ARTIST` |
| Genre | `TCON` | `©gen` | `GENRE` |
| Cover | `APIC` | `covr` | Not supported |
| Provider's song ID | `TXXX` named `song_id` | Custom item `song_id` | `SONG_ID` |
| YouTube link | `TXXX` named `youtube_url` | Custom item `youtube_url` | `YOUTUBE_URL` |

- New downloads are M4A or WebM. MP3 files you already have can use ID3v2.3 or v2.4.
- The song ID and YouTube link let an import recognise a file that has no entry in
  [`downloaded.json`](library-data.md#downloaded-audio-downloadedjson).
- Writing tags never changes the sound, and other programs' tags are kept when missing details are filled.
- `AudioMetadata` reads and writes tags, with one class per format: `Mp3AudioMetadata`, `Mp4AudioMetadata` and
  `WebmAudioMetadata`.

### Where the details come from

Every provider gives a title and artist. The rest depends on the provider:

| Provider | Album | Album artist | Genre |
|---|---|---|---|
| Amazon Music | Yes | No | No |
| Apple Music | Yes | Yes | Yes |
| Spotify | Yes | No | No |
| YouTube | Official audio only | No | No |

A song without an album gets the one named by its YouTube video, when that is official audio.

### Covers

Covers are 256x256 JPEGs of at most 128 KB, made by `CoverArtResizer`. The song's own cover is preferred over the playlist's.
Downloads add covers only when the program asks for them, and a cover that cannot be loaded never fails the song.

## Fill missing details

`EnrichmentJob` adds the cover, genre, album and album artist where they are blank, from
[MusicBrainz](https://musicbrainz.org/) and the [Cover Art Archive](https://coverartarchive.org/). Existing details are
never replaced.

| Input | Step and responsibility | Output |
|---|---|---|
| Audio file | `EnrichAudioAction` reads its tags and stops if nothing is missing | Missing details |
| Title and artist | `MusicBrainzSource` searches, waiting about a second between requests as the service requires | Possible recordings |
| Possible recordings | `MetadataMatcher` needs the same title, artist and version, and a length within 5 seconds or 3%, whichever is larger | One match, or none |
| Match | Load the cover if the file has none | Cover |
| Details and cover | `AudioMetadata.fillMissing` changes a copy, which then replaces the file | Updated audio |

- If the file already names a different album, only the genre is filled.
- M4A and MP3 get covers and text, and WebM gets text. Other formats are reported as unsupported.
- The program decides whether covers are added. The result counts the files filled, already complete, not found, unsupported
  and failed.
- The run stops with a reason when MusicBrainz cannot be reached. Files already filled stay filled.
