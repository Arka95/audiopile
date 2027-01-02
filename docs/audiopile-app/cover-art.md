# Playlist cover art

[App guide](README.md) | [App development](dev.readme.md)

How to make and add the playlist covers that come with the app.

## Image prompt

Replace the bracketed parts for each picture.

> Create square 1:1 original album-cover art for **[PLAYLIST THEME]**. The unmistakable main subject is **[CENTRAL SUBJECT]**, centered and occupying roughly 55–70% of the image. Keep the subject clear and visually dominant at 256×256; use smaller secondary motifs only to frame it.
>
> Use a mature psychedelic expressionist festival-poster aesthetic: bold graphic shapes, expressive painted marks, and layered screenprint or linocut texture. Choose **[THEME-SPECIFIC PALETTE AND MATERIALS]** freely to suit the subject; the collection's identity comes from its expressive treatment and texture, rather than a fixed CMY/neon palette. Compose with strong contrast, a clear silhouette, and deliberate negative space.
>
> Make the subject feel striking, expressive, and original—not a children's cartoon or a diffuse all-over pattern. No text, lettering, logos, watermarks, or copied characters/artwork. Keep any theme-specific supporting details subordinate to the centered subject.

## Subject direction

| Theme | Central subject | Palette and supporting details |
|---|---|---|
| Explosion | Recognizable mushroom-cloud blast with a fiery stem | Red, vermilion and incandescent orange against charcoal smoke, ash and a scorched horizon |
| EDM | Headphone-wearing DJ | Expressive color planes and soundwave framing |
| Trance hippie | Large open eye | Luminous iris with subordinate flowers and spirals |
| Underwater | Jellyfish above a visible seabed | Deep teal/cobalt water, filtered sunlight, coral and sea plants |
| Gym | Roaring lifter with a loaded barbell, fully in view | Gunmetal and charcoal with orange-red flames, embers and chalk smoke |
| Bubblegum | Giant pink bubble blown from glossy lips | Hot pink, cherry, turquoise and lemon with gum strands and a disco-ball reflection |
| Disco cat | Cat diva in heart-shaped glasses | Hot pink, violet, tangerine and gold with a ringed planet and disco ball |
| Yin yang | Two floating figures clasping hands | Black and white halves with warm skin tones, in anime style after a hand-drawn original |
| Gothic skull | Cracked skull with a crown of iron thorns and black roses | Black ink on bone-grey paper with a crimson moon, ruined cathedral and ravens |
| Pixel adventure | Sea dragon rising before a glowing sapphire | Pixel art in sapphire, cobalt and cyan with a young explorer on a small island |
| Mermaid dive | Mermaid inside a towering sardine run, seen from the seabed | Near-black navy and teal with one shaft of light, dark fish up close and a glowing reef |

## Add a cover

1. Save the picture as a 256x256 lossless WebP named `<name>_art.webp` in
   `audiopile-app/app/src/main/res/drawable-nodpi`.
2. Add it to the end of `PlaylistCoverArt` and its name to the end of `playlist_cover_art_choices` in
   `res/values/strings.xml`. Both lists must have the same order.

Keep existing positions when replacing or renaming a cover, because playlists remember their choice by position.
