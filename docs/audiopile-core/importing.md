# Importing

[Core guide](README.md) | [Core development](dev.readme.md) | [Library data](library-data.md) | [Playlists and tags](metadata.md)

How a link becomes audio files and a playlist, and what happens when something fails.

## One playlist

`PlaylistImportJob` prepares the run, and `ImportWorkflow` runs three steps.

| Input | Step and responsibility | Output |
|---|---|---|
| Link | `ImportPlaylistAction` reads the playlist, saves it and its new Tracks in the Store, and leaves out blocked ones | Tracks to download |
| Tracks | `DownloadAudioAction` downloads each distinct Track once, several at a time, and saves the results | Audio files and updated rows |
| Downloaded Tracks | `PublishPlaylistsAction` adds them to the local playlist and sets the sync time if every Track succeeded | M3U file and `ImportWorkflow.Report` |

- The last step also runs after a failure or a stop, so finished downloads always reach the playlist.
- Two imports into the same library wait for each other.
- Interrupted runs continue: audio already saved is found in the [audio records](library-data.md#downloaded-audio-downloadedjson)
  and reused.

The last step follows the [rules for adding songs to a local playlist](metadata.md#what-sync-does-to-a-local-playlist).

## Reading providers

`Provider.detect` recognises a link without using the network. Each importer returns a `ProviderPlaylist` with
`ProviderTrack`s, so later steps are the same for every provider.

| Provider | How it is read | Incomplete lists |
|---|---|---|
| Amazon Music | The host's browser opens the page, and `AmazonPlaylistImporter` collects rows while it scrolls | Fails when fewer songs are found than the page says |
| Apple Music | `AppleMusicPlaylistImporter` reads the data inside the page, then asks iTunes for genre and album artist | Fails when the count does not match |
| Spotify | `SpotifyPlaylistImporter` reads the data inside the page, and the embedded player when it shows more songs | Imports what is visible and marks it partial |
| YouTube | `YouTubePlaylistImporter` follows every page through NewPipe | Skips unavailable videos and marks it partial |

| Failure code | Meaning |
|---|---|
| `source_format_changed` | The page looks like a playlist but cannot be understood, so the provider may have changed it. Nothing is added |
| `source_incomplete` | Amazon or Apple returned fewer songs than expected |
| `DRIVE_STORE_INVALID` | A library CSV file is damaged. The files stay unchanged |

Provider IDs keep their letter case: Apple IDs start with `apple:`, and Spotify and YouTube IDs are stored with a provider
prefix and as hexadecimal text.

## Downloading audio

| Input | Step and responsibility | Output |
|---|---|---|
| Track | Reuse existing audio, or use its YouTube link. Otherwise search and compare five results | A video |
| Video | `NewPipeClient` lists its audio. `AudioFormat.select` picks the best bitrate up to the preference, or the lowest above it | One audio link |
| Audio link | `HttpAudioDownloader` downloads 10 MiB parts and continues after a short interruption. YouTube is much slower when asked for the whole file | Complete audio |
| M4A audio | `M4aRepackager` rearranges the file without converting the sound | M4A that can hold tags |
| Audio and Track details | Write [tags and the optional cover](metadata.md#tags-in-audio-files), then move the file into `Music` | Library audio and its record |

### Retries

A Track gets three attempts.

| Problem | Next attempt |
|---|---|
| Refused with HTTP 403 (`access_denied`) | A new link for the same video. If that is refused too, another video |
| Sign-in needed (`auth_required`) | Another video |
| No match (`no_match`) | Another search |

`DownloadRetryHandler` and `AudioSourceRecovery` hold these rules. `SingleTrackDownload` applies them to one song, for the
recommender and single song links.

### Stopping

A stop is checked four times a second, including while downloads wait for the network. Connections are closed, threads end,
and the songs already finished are published.

## Several playlists

`MultiPlaylistImportJob` imports many links as one job.

- Several workers each take a playlist through all steps before taking the next, so a playlist is ready as soon as its own
  songs are.
- Reading and downloading overlap. Saving and publishing happen for one playlist at a time.
- A Track in several playlists is downloaded once. Other workers wait for it and reuse the result.
- A playlist that fails is recorded and the others continue. A stop still publishes what was downloaded.

| Status | Meaning |
|---|---|
| `COMPLETED` | Everything succeeded |
| `PARTIAL` | A playlist or a Track failed |
| `CANCELLED`, `FAILED` | The job was stopped or ended with an error |

`ImportProgress` always describes the whole job: finished playlists, and Tracks found, downloaded, reused and failed. The
number of Tracks grows while playlists are still being read.

### Developer databases

Both are off by default and opened only when switched on in `DeveloperOptions`.

| Database | Contents | Deleted |
|---|---|---|
| `import-staging.sqlite` | Playlists read by the current job, kept there instead of in memory | When the job ends |
| `performance-stats.sqlite` | `job_performance` has one row per job, including the error trace. `download_timing` has one row per download | After 7 days |

A job that was interrupted is marked `ABANDONED` after 24 hours. Failing to write statistics never affects an import.

## Timing names

`ImportMetrics` reports how long each step takes. Steps can overlap.

| Part | Names |
|---|---|
| Open the library | `store_open`, `audio_index_reconcile` |
| Read the playlist | `playlist_extract`, `store_update`, `youtube_lookup`, `source_search`, `source_streams` |
| Download | `audio_download`, `audio_transfer`, `container_prepare`, `cover_art_load`, `cover_art_fetch`, `cover_art_resize`, `audio_tag` |
| Save | `audio_lookup`, `audio_publish`, `music_publish`, `tracker_checkpoint`, `store_checkpoint` |
| Publish | `playlist_append`, `playlist_publish`, `tracker_reconcile` |
