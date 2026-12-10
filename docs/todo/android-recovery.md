# Android follow-up

[Audiopile](../../README.md) | [Android user guide](../../audiopile-app/docs/README.md) |
[Android development](../../audiopile-app/docs/dev.readme.md)

## Planned product enhancements

| Feature | Scope and acceptance |
|---|---|
| Audio metadata enrichment | Use the MusicBrainz API to match recordings and enrich genre, artist, recording/release dates and album information. Resolve album artwork through Cover Art Archive and investigate a licensed source for lyrics; verify linked-source coverage rather than assuming MusicBrainz returns artwork or lyric text directly. Define matching confidence and existing-tag overwrite rules before implementation. |
| Remote playlist UI revamp | Show the last successful sync time and whether each song and playlist is downloaded, using a small download icon beside the item, similar to Amazon Music. Distinguish complete, partial, pending and failed states, and base availability on accessible local audio rather than catalog membership alone. |
| Chromecast in Now Playing | Add receiver discovery/selection and casting controls to Now Playing, with clear connected, disconnected and reconnecting states. Verify supported audio formats and receiver access to the selected source. |
| Google Drive playlist upload and streaming | Add an upload-icon action to send a playlist to Google Drive and support streaming authorized audio from Drive. Define whether uploads include referenced audio or only the playlist, how playlist paths resolve, and how sign-in, access loss and interrupted transfers are handled. |

## Recovery

| Issue | Scope and acceptance |
|---|---|
| Missing downloaded audio | Catalog and tracker hits currently trust recorded paths, so a deleted file can be counted as reused. Design a confined existence check and recovery policy that distinguishes missing files from inaccessible providers, preserves checkpoints on transient errors, and tests both cases before changing reuse behavior. |
