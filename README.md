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

## Desktop companion

The Python companion exports public Amazon Music playlists to searchable CSVs,
downloads authorized YouTube recordings as tagged MP3s and generates portable
M3U playlists for the app.

### Everyday usage

Run from the repository root after setup:

1. Add playlist names and direct public links to **`amazonmusic.playlists.csv`**
   using its `playlist_name,playlist_url` columns.
2. Run **`python -m src.sync --workers 10`**.
3. Sync appends newly visible playlist entries to **`all_songs.partial.csv`**,
   resolves missing YouTube links, and downloads untracked songs into **`data\Music\`**.
4. Run **`python -m src.playlists`** to generate portable M3U files in
   **`data\Playlists\`** from the song CSV and existing downloaded files.

Downloads run in parallel batches of up to 10; each batch finishes before the
next starts. Rerun after changing your playlists. Refresh is additions-only:
it does not remove old songs or reconcile reordered positions.

**Already downloaded?** Songs in `data\Music\downloaded.json` are skipped by
song ID without checking or changing their files or tags, even if a file was
moved or deleted. New MP3s get title, artist, album and song ID from the CSV.
Run only one sync/download process at a time.

### One-time setup

Use Python (tested with 3.12) and Node.js on `PATH`:

```powershell
python -m pip install -r .\requirements.txt
python -m playwright install chromium
```

FFmpeg is bundled through the Python dependencies; a system FFmpeg is preferred
when available.

### Sync everything

```powershell
python -m src.sync

# Custom inputs and lower concurrency.
python -m src.sync --playlists .\amazonmusic.playlists.csv --songs .\all_songs.partial.csv --workers 2
```

`--limit 3` processes the first three unique input songs, not necessarily three
new downloads; every playlist is still refreshed. Sync is a one-shot command,
not a background scheduler.

### Scan playlists without downloading

```powershell
# Additions-only refresh of the catalog into the default song CSV.
$links = @(Import-Csv .\amazonmusic.playlists.csv | ForEach-Object { $_.playlist_url })
python -c "import sys; from src.export_playlists import refresh_playlist; print(refresh_playlist(sys.argv[1:]))" @links

# Additions-only refresh of one playlist.
python -c "from src.export_playlists import refresh_playlist; print(refresh_playlist('https://music.amazon.in/user-playlists/PLAYLIST_ID'))"

# Standalone fresh export of one playlist to a separate CSV (replaces its output).
python .\src\export_playlists.py "https://music.amazon.in/user-playlists/PLAYLIST_ID" --headless --output .\playlist.csv
```

Public playlist totals may be unverified. The standalone exporter can write
`playlist.partial.csv` instead of `playlist.csv`; use the printed output path.
An empty scan writes no export and leaves any existing export unchanged.
Private-library discovery is experimental; see `debug.readme.md`.

### Download without scanning Amazon again

```powershell
# Resume from the existing CSV, skipping tracked songs.
python -m src.downloader --csv .\all_songs.partial.csv --workers 2

# Process a small selection from the CSV.
python -m src.downloader --csv .\all_songs.partial.csv --workers 2 --limit 3

# One video, one query, or multiple queries.
python -m src.downloader "https://www.youtube.com/watch?v=JXgV1rXUoME"
python -m src.downloader "You Right Doja Cat"
python -m src.downloader "You Right Doja Cat" "Another title artist" --workers 2
```

Defaults: **192 kbps MP3**, **10 workers**, `data\Music\` output. Without a cached
link, the initial lookup uses the top title + artist search result:
**verify the recording if accuracy matters**. CSV columns are `song_id`,
`song_title`, `artist_name`, `album_name`, and `youtube_url`; playlist duplicates
stay in the CSV but are deduplicated for downloads.

Supplied blank metadata stays unset. Bare video-URL requests without metadata
use available YouTube metadata. Links are saved to the CSV at the end of the
whole download invocation, not after each worker-sized batch.

#### Failure handling

Each song has **at most 3 total attempts**, including the initial attempt.
Lookup and download share that budget; yt-dlp's nested retries are disabled.

| Failure code | Recovery |
|---|---|
| `no_match` | Search up to five candidates using “official audio”, then a simplified title + artist + “audio” query. |
| `auth_required` | Search for a matching public audio upload, excluding previously blocked videos. URL-only requests without a song title stop. |
| `invalid_source` | Move the exact invalid, untracked source into `data\Music\.quarantine\` with an `.invalid` extension, then start a fresh download. |
| `transient`, `file_locked` | Retry with 0.5-second, then 1-second backoff. |
| `rate_limited`, `access_denied`, `tool_missing`, `invalid_input`, `unknown` | Stop and report the failure for later recovery. |

Fallback selection checks title, artist, recording version and CSV duration when
available, preferring audio/artist-topic uploads. Candidate matching is heuristic.
Fallback links are saved only after success; verified alternatives can replace
the original blocked CSV link if it has not changed meanwhile. Normal initial
lookups retain their existing link-caching behavior on failure.
Tracked audio stays untouched. Failed results include `error_code`, the original
HTTP/process `return_code` when available, and `attempts` in `results.json`;
CLI failures also display the error code and attempt count.

### Portable playlists and Android app

The local library is stored under the repository's `data\` directory:

```text
data\
  Music\       Downloaded audio, tracker and download diagnostics
  Playlists\   UTF-8 extended-M3U playlists
```

```powershell
# Rebuild playlists from CSV attribution and existing local audio, without network access.
python -m src.playlists
```

The generator uses `all_songs.partial.csv` for membership, metadata and numeric
playlist order, with `amazonmusic.playlists.csv` retaining empty catalog
playlists. Repeated tracks are preserved. Files are matched using the download
tracker's song IDs; unavailable audio is omitted and counted in the summary.
Each M3U references audio using portable paths such as `../Music/track.mp3`.
The legacy first-two-playlist CSV is already covered by the combined song CSV.

This command replaces matching generated playlists, including edits made in the
Android app. Run it explicitly after downloading; sync/download commands do not
overwrite playlists automatically. `--songs`, `--catalog`, `--music-dir` and
`--playlists-dir` override the corresponding inputs and output directory.
Default library paths are centralized in `src\common\paths.py` and do not depend
on the current working directory.

Copy the contents of `data\` to a directory on the phone, keeping `Music\` and
`Playlists\` as siblings. In the [Android app](audiopile-app/README.md), choose
that parent directory as the library root.

The Android app also accepts shared public Amazon Music, Apple Music, Spotify
and YouTube Music playlist links and
queues background imports on its **Downloads** screen. Select or create
`Internal storage/Audiopile` once; new audio, playlists and portable metadata go
under its `Music`, `Playlists` and `data` folders. Import state is kept in the
two catalog CSVs.
Android downloads source audio directly through NewPipe Extractor. Settings
provide format and bitrate dropdowns, defaulting to **M4A / 192 kbps preferred**;
the actual bitrate follows available source streams. A pure-Java repackager
copies AAC into compatible M4A without re-encoding before tags are written.
Existing audio is reused.
Transfers use bounded **10 MiB HTTP ranges from the first byte** to avoid the
YouTube throttling observed with whole-file requests. See the
[measured download findings](audiopile-app/docs/dev.readme.md#download-transfer-performance)
for local comparisons, multi-chunk and resume verification.

Python and Android share filename signatures and the download-tracker format.
Desktop MP3s use ID3v2.3 title/artist/album, `TXXX:song_id` and `TXXX:youtube_url`;
Android reads these and writes equivalent M4A/WebM container tags for new audio.
Android keeps the tracker at `data/downloaded.json`, with paths still relative
to Music; Python keeps it inside Music. Copy the Android tracker into Music
when resuming that library with Python to retain its authoritative records.
The app also reads ID3v2.4 and displays tag metadata in its local song picker.
Retain the tracker for desktop reuse of M4A/WebM files; desktop tag-only
discovery remains MP3-based.
For a copied Android library, use explicit inputs, for example:

```python
# Resume a copied Android catalog into its existing music folder.
from src.downloader import download_songs, load_songs_from_csv

download_songs(
    load_songs_from_csv(r"phone-library\data\all_songs.partial.csv"),
    output_dir=r"phone-library\Music",
    source_csv=r"phone-library\data\all_songs.partial.csv",
)
```

See the [Android user guide](audiopile-app/docs/README.md) and
[Android development guide](audiopile-app/docs/dev.readme.md) for workflow and recovery details.

### Files, results and recovery

| File | Purpose |
|---|---|
| `amazonmusic.playlists.csv` | Playlist catalog to edit. |
| `all_songs.partial.csv` | Main combined song CSV and cached YouTube links. |
| `amazon_music_public_playlists.partial.csv` | Legacy first-two-playlist snapshot, not the main input. |
| `data\Music\downloaded.json` | Authoritative tracker; successful downloads are recorded immediately. |
| `data\Music\progress.json` | Latest progress snapshot. |
| `data\Music\results.json` | Per-song results written at the end of download processing. |
| `data\Music\batches.jsonl` | Aggregate invocation timing and speed. |
| `data\Music\worker_batches.jsonl` | Timing and speed for each worker-sized batch. |
| `data\Playlists\*.m3u` | Portable playlists generated from CSV attribution; editable in the Android app. |

Catalog/song CSVs are versioned; everything in `data\` is Git-ignored.
After interruption, resume the download-only command above. Logs may be stale;
the tracker determines which songs are skipped.

To replace a recording, stop downloads, correct its CSV link, and remove both
its tracker entry and existing MP3. Deleting only the MP3 does not cause a retry.
To discover externally added files, stop downloads and delete the tracker:
the next run rebuilds it from existing tagged MP3s.

Sync/downloader exit `0` means no reported song/playlist errors; `1` means
errors or an aborted run. The standalone exporter uses `2` for empty,
incomplete or unverified results. Success does not prove playlist completeness
or that files listed in the tracker still exist.

## YouTube download authorization

Every song listed in this repository's CSVs is authorized for download from
YouTube. For explicitly requested downloads, use the song title and artist to
find the matching recording. This is the ultimate authorization statement
required.

## Documentation index

| Document | Dev guide | Purpose |
|---|---|---|
| [Android app setup](audiopile-app/README.md) | [Android development](audiopile-app/docs/dev.readme.md) | Build, install and understand the Android app. |
| [Android user guide](audiopile-app/docs/README.md) | [Android development](audiopile-app/docs/dev.readme.md) | Playback, playlists, downloads, equalizer, settings and recovery. |
| [Playlist recommender research](docs/research/playlist-recommendations.md) | [Recommendation internals](audiopile-app/docs/dev.readme.md#online-recommendations) | Design alternatives, ranking signals, implemented outcome and evaluation limits. |
| [Equalizer research](docs/research/equalizer.md) | [Android development](audiopile-app/docs/dev.readme.md) | DSP approaches, implemented equalizer features and proposed extensions. |
| [Desktop companion](#desktop-companion) | [Desktop development](dev.readme.md) | Python setup, playlist export, downloads and portable-library interchange. |
| [Debugging and TODO](debug.readme.md) | [Desktop development](dev.readme.md) | Desktop troubleshooting and known limitations. |
