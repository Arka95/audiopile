# Planned work

[Back to Audiopile](../../README.md) | [App guide](../audiopile-app/README.md) | [Project development](../dev.readme.md)

## Features

| Feature | Scope and acceptance |
|---|---|
| Release dates and lyrics | **Fill missing details** adds covers, genres, albums and album artists. Extend it with release dates from MusicBrainz, and find a licensed source for lyrics. |
| Remote playlist UI revamp | Show the last successful sync time and whether each song and playlist is downloaded, using a small download icon beside the item, similar to Amazon Music. Distinguish complete, partial, pending and failed states, and base availability on accessible local audio rather than catalog membership alone. |
| Chromecast in Now Playing | Add receiver discovery/selection and casting controls to Now Playing, with clear connected, disconnected and reconnecting states. Verify supported audio formats and receiver access to the selected source. |
| Google Drive playlist upload and streaming | Add an upload-icon action to send a playlist to Google Drive and support streaming authorized audio from Drive. Define whether uploads include referenced audio or only the playlist, how playlist paths resolve, and how sign-in, access loss and interrupted transfers are handled. |
| Equalizer extensions | The proposed parts listed in [equalizer research](../research/equalizer.md), starting with ReplayGain. |

## Recovery

| Issue | Scope and acceptance |
|---|---|
| Missing downloaded audio | Catalog and tracker hits currently trust recorded paths, so a deleted file can be counted as reused. Design a confined existence check and recovery policy that distinguishes missing files from inaccessible providers, preserves checkpoints on transient errors, and tests both cases before changing reuse behavior. |
