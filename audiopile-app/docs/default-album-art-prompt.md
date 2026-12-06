# Default Album Art Prompt

Use this reusable prompt for future playlist-theme artwork. Replace the bracketed fields for each image.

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
| Gym | Metallic dumbbell | Gunmetal, silver and chrome with orange-red flames and ember reflections |

## App resources

Bundled covers are 256×256 lossless WebP images in `app/src/main/res/drawable-nodpi`,
named `<name>_art.webp`. `PlaylistArtwork` and `playlist_artwork_choices`
share the same ordering; retain existing slots when replacing or renaming covers
so saved playlist selections continue to resolve to their corresponding artwork.
The jellyfish cover is `underwater_art.webp`, the record is `vinyl_art.webp`,
and the crowned theatrical mask is `royal_opera_art.webp`.
