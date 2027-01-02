[Back to Audiopile](../../README.md) |
[User guide](../../audiopile-app/docs/README.md#playlist-recommendations) |
[Implementation guide](../../audiopile-app/docs/dev.readme.md#online-recommendations)

# Playlist recommender research and outcome

Status: implemented for local Android playlists. Audiopile combines online
related-song discovery with an on-device, playlist-aware ranking function.
Saved suggestions, previews, dismissals and permanent playlist additions are
integrated into the app. Recommendation quality has not been quantitatively
benchmarked.

## Goal and design alternatives

Find new recordings that fit an existing M3U playlist, use the listener's library
as context, and avoid suggesting music already owned. The implementation uses
the existing NewPipe integration without a separate recommendation backend.

| Approach | Strengths | Constraints | Decision |
|---|---|---|---|
| Local metadata similarity | Simple, offline and explainable | Can organize owned music but cannot discover recordings absent from the library by itself | Use local metadata for artist affinity and ownership exclusion |
| Collaborative filtering | Can discover relationships from many listeners' behavior | Requires interaction data, training and a serving strategy; a new local library has a cold-start problem | Not implemented |
| Audio embeddings or a learned content model | Can compare musical characteristics beyond artist names | Requires an embedding model, accessible audio and a searchable candidate catalog | Being researched in the [Python code](#python-research-code); the app does not use it |
| Provider-related candidates plus local ranking | Reuses online discovery while adapting results to the current playlist and library | Depends on provider availability and imperfect upload metadata | Implemented through YouTube/NewPipe and a deterministic weighted ranker |

These are architectural tradeoffs. There is no recorded head-to-head relevance
benchmark of these alternatives.

## Architecture and feedback cycle

### Implemented: fixed-weight recommendation cycle

The current app uses four fixed ranking weights. Dismissals update playlist
exclusions, and successful additions update library context. Neither operation
trains a model. Read the diagram clockwise.

![Implemented recommendation cycle: playlist context, provider discovery, fixed-weight ranking, suggestions, actions and saved state](diagrams/recommender-current.svg)

**Backed by:** `OnlineRecommender.java:39-119`,
`PlaylistRecommendationLoader.java:40-70`, `YouTubeRelatedTracks.java:54-81`,
`RecommendationBatches.java:139-165`,
`PlaylistRecommendationsViewModel.java:178-322`, and the
[audio/job lifecycle](../../audiopile-app/docs/dev.readme.md#online-recommendations).
Important boundaries: reopening restores the saved order and prunes newly owned
songs locally; it does not rerank or contact the provider automatically. Failed
refreshes retain the previous list, and unreadable library metadata blocks new
ranking. Only displayed suggestions are prefetched, with full-recording data
costs. Previewing does not make a song library-owned. A future training dataset
would need explicit relevance labels: a shown, previewed or dismissed song alone
is not a reliable positive or negative preference.

### Unimplemented alternate proposal: learned ranking weights

This alternative would fit the same four signal weights offline, validate them
against the fixed-weight baseline, and distribute a versioned weight artifact
to the on-device ranker. Provider retrieval, ownership filtering and the
per-playlist experience would reuse the existing implementation.

![Unimplemented alternate proposal: labeled playlist examples, offline training and validation, versioned weights, provider retrieval, on-device ranking and explicit relevance feedback](diagrams/recommender-learned-proposal.svg)

**Backed by:** the proposed design in this section and the requested training
cycle. The existing signal and provider interfaces are linked under
[implementation evidence](#implementation-evidence). Dataset collection,
training, artifact loading, release gates and rollback are unimplemented.

**When it makes sense:** use this alternative once representative, opt-in
playlist relevance labels are available and repeatable evaluation shows better
recommendations than the fixed-weight baseline. Keep training, validation and
final-test playlists separate. The gain should justify maintaining a trainer,
versioned feature/weight compatibility, deployment and rollback. Until then,
the current ranker is the simpler, explainable baseline.

## Implemented discovery and ranking

| Input | Step and responsibility | Output |
|---|---|---|
| Playlist titles and artists | Select up to six unique, evenly spread seed queries; rotate selection after the known candidate pool is exhausted | Playlist-specific discovery queries |
| Each query | Use the first YouTube search match and collect related uploads; try its radio mix when fewer than ten related items are available or the related lookup fails | Candidate uploads grouped by seed |
| Upload metadata and library index | Keep recordings lasting 60–900 seconds; clean promotional title/channel decorations, reject obvious non-music uploads and exclude owned recordings | Eligible, deduplicated recordings |
| Eligible recordings | Combine cross-seed support, related-list position and playlist/library artist affinity | Stable ranking, with URL as the tie-breaker |
| Ranking and playlist history | Prefer at most two recordings per artist, then relax the cap if needed; exclude seen and dismissed recording identities | A configurable batch of 3–8 suggestions, default 5 |

The ranker max-normalizes each signal across the current candidate set and uses:

`score = 1.0 * support + 0.5 * position + 0.6 * playlistAffinity + 0.4 * libraryAffinity`

| Signal before normalization | Definition | Rationale |
|---|---|---|
| Support | Number of distinct seeds surfacing the recording | Prefer candidates connected to more than one part of the playlist |
| Position | Sum of `1 / (1 + zeroBasedPosition)` across supporting seed lists | Retain the provider's ordering signal without letting repeated uploads inflate one seed's contribution |
| Playlist affinity | 1 when a candidate artist overlaps a playlist artist, otherwise 0 | Preserve playlist context |
| Library affinity | `log(1 + matchingArtistTrackCount)` across the library | Add personal artist familiarity with diminishing returns |

A signal with a zero maximum contributes zero. The weights are implementation
heuristics, not fitted parameters or confidence probabilities. There is no
learned genre, mood, audio-similarity or listening-history model.

Ownership checks use video IDs in downloaded filenames and normalized
title/artist metadata. Alternate uploads merge by cleaned recording metadata.
These heuristics can miss duplicates with incomplete tags or conflate versions.
The first search result is also an approximate seed match.

## Product outcome

| Area | Implemented outcome |
|---|---|
| Continuity | Ordered suggestions, seen history and dismissals persist per library root and exact playlist document; reopening restores them without an automatic provider refresh |
| User control | Recommendations default on; Settings controls enablement and the 3–8 count. Refresh advances unseen candidates, and left swipe dismisses a recording for that playlist |
| Preview | Displayed suggestions warm in the background. A tap plays up to 30 seconds from prepared local audio, starting one-third into the recording, capped at a 60-second start |
| Temporary audio | Up to 20 complete recordings are retained separately from the permanent library; compatible audio is shared across preparation, replay and adding, with in-use recordings protected from eviction |
| Permanent additions | **+** targets the current playlist; the adjacent destination action targets another selected local playlist. Compatible temporary bytes or existing library audio are reused |
| Failure handling | Partial seed successes remain usable; an unreadable library blocks ranking, failed refreshes retain the prior batch, and background warming failures allow an explicit retry |

Preparation downloads full recordings, including background warming; the
30-second preview limit does not limit transfer size. Android can clear temporary
cache files. Permanent audio publication and playlist append are separate steps,
so an append failure can leave saved library audio.

## Python research code

`src/recommender` tries out models that are not in the app. It reads the playlists and `downloaded.json` of an
[Audiopile folder](../audiopile-core/library-data.md) and recommends songs already in that library.

From the repository root, install the packages it needs:

```powershell
pip install -r requirements.txt
```

Each command is run as `python -m src.recommender --data-dir <Audiopile folder> <command>`. Without `--data-dir` it uses
the repository's `data` folder.

| Command | What it does | Output |
|---|---|---|
| `embed` | Analyzes each song's sound, genre and mood with pretrained models, which are downloaded into `models` on first use | `recommender/embeddings.npz` in the Audiopile folder |
| `train` | Trains a small layer on top of those results from your playlists; run `embed` first | `recommender/projection.npz` |
| `tune` | Finds the scoring weights that best predict your playlists | `recommender/profile.json` |
| `evaluate` | Measures how often songs held back from a playlist are recommended for it | Printed scores |
| `recommend "<playlist>"` | Recommends library songs for a playlist | Printed list |
| `similar "<artist - title>"` | Lists library songs similar to one song | Printed list |
| `mix <activity>` | Makes a list for an activity such as `workout`, `study` or `sleep`; run `embed` first | Printed list |

The pretrained model weights are licensed CC BY-NC-SA 4.0 for personal, non-commercial use.

## Evidence and remaining evaluation

Existing offline regressions cover ownership exclusion, duplicate-upload merging,
seed rotation, ranking signals, batch diversity/history, snapshot isolation,
partial provider recovery, radio fallback and temporary-audio lifecycle.
Reported vlog and sports-highlight candidates led to focused non-music filters
and regression cases; legitimate covers, remixes and live music remain supported
by those cases.

Earlier device checks demonstrated additions to the current and another playlist,
including reuse of temporary bytes and playback of the saved recording. This is
functional evidence, not a measured improvement in relevance. Live provider
availability, heuristic seed matching and non-music filtering remain limitations.

A recommendation-quality evaluation still needs representative playlists and
judged top-k results: precision, artist diversity, novelty relative to the library,
and false exclusions of legitimate recordings. No precision, latency, bandwidth
savings or comparative model-quality measurements are claimed here.

## Implementation evidence

- [Candidate discovery and radio fallback](../../audiopile-app/app/src/main/java/com/audiopile/app/importing/providers/youtube/YouTubeRelatedTracks.java)
- [Seed selection, normalization, ownership exclusion and weighted scoring](../../audiopile-app/app/src/main/java/com/audiopile/app/recommendations/OnlineRecommender.java)
- [Partial-result handling and seed metadata reuse](../../audiopile-app/app/src/main/java/com/audiopile/app/recommendations/PlaylistRecommendationLoader.java)
- [Batch diversity, seen history and dismissals](../../audiopile-app/app/src/main/java/com/audiopile/app/recommendations/RecommendationBatches.java)
- [Ranking and non-music regression cases](../../audiopile-app/app/src/test/java/com/audiopile/app/recommendations/OnlineRecommenderTest.java)
- [Module tests](../../audiopile-app/app/src/test/java/com/audiopile/app/recommendations) and [implementation/lifecycle details](../../audiopile-app/docs/dev.readme.md#online-recommendations)
