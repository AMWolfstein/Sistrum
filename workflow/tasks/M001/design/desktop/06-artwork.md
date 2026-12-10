# Artwork and palette (`D-ART`)

Sources: `Airmedy/Domain/Artwork/*`, `Airmedy/Application/Artwork/*`,
`Airmedy/Infrastructure/Library/NativeMetadataArtworkFiles.swift`,
`Airmedy/Infrastructure/Library/DiskArtworkCache.swift`,
`Airmedy/Infrastructure/Library/NativeLibraryFiles.swift`, `catalog/artwork`,
`catalog/artist-artwork-plugins`. Tests: `ArtworkPaletteTests`, `ArtistArtworkLookupTests`,
`ArtistArtworkPluginTests`, `LivingArtworkTests`, `RecentlyAddedGridCellTests`.

## Track and album artwork

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-ART-01 | Artwork resolution order is embedded track artwork, then folder/album artwork, then a generated placeholder. Album artwork is shared by tracks that have none. | `LibraryService`, `DiskArtworkCache`; `SQLiteTests.testRecentlyAddedUsesCreationOrderLimitAndAlbumArtworkFallback` | MUST. |
| D-ART-02 | Embedded/fetched images are accepted only as JPEG or PNG, ≤ 32 MiB, ≤ 16384 px per side, ≤ 40 MP. Other data is ignored and falls back. | `NativeMetadataArtworkFiles.swift` | MUST. |
| D-ART-03 | Cached variants are content-addressed by the hash of the source bytes at 64 px and 640 px; the same bytes never produce duplicate files. | `DiskArtworkCache.swift` | MUST. Cache is not backed up and can be cleared. |
| D-ART-04 | Artwork cache writes are atomic (temp then rename); a partial write never becomes a readable cache entry. | `DiskArtworkCache` | MUST. |
| D-ART-05 | Album artwork fallback is the first track's artwork in album order; changing it refreshes only affected views, not the whole library. | `LibraryService`, `PlaylistTests.testBrowserCoverRefreshTargetsOnlyFavoriteDependentFallbacks` | SHOULD. |
| D-ART-06 | Playlist covers use the first four tracks' artwork in membership order. | `PlaylistTests.testPlaylistCoverUsesOnlyFirstFourTracks` | MUST for playlist UI. |

## Palette extraction

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-ART-07 | Palette extraction samples the artwork at 64 px (and 24 px for a secondary pass), clusters into **3** colors with k-means for **10** iterations. | `ArtworkPalette.swift` | MUST. Deterministic seeding required. |
| D-ART-08 | "Vibrant" picks the cluster with the highest saturation-weighted score; `counts [3993, 90, 13] → index 0`. "Dominant" is the largest cluster. | `ArtworkPalette.mostVibrant`; `ArtworkPaletteTests` | MUST. Weights are in source and asserted. |
| D-ART-09 | "Muted" prefers a cluster that is neither vibrant nor dominant and has enough pixels; if none qualifies it falls back to the backdrop. Vectors: `counts [3690,381,25], vibrant 1, dominant 0 → backdrop`; `counts [2043,1473,580], vibrant 2, dominant 0 → centers[1]`. | `ArtworkPalette.muted`; `ArtworkPaletteTests` | MUST. |
| D-ART-10 | Color math: average is per-channel integer mean (`(20,40,60)+(40,60,80) → (30,50,70)`); hex is uppercase `#RRGGBB`; hex parsing is case-insensitive and rejects malformed strings. | `ArtworkPalette.average/hex`; `ArtworkPaletteTests` | MUST. |
| D-ART-11 | Default palette when extraction is impossible is `#E11D48` (primary), `#6B7280` (muted), `#1F2937` (backdrop). | `ArtworkPalette` | MUST. Asserted default state uses `#E11D48`. |
| D-ART-12 | Every theme color derives a readable foreground; `ThemeColor(hex).foreground` is not the same as the background color. | `Domain/Playback/ThemeColors.swift`; `AppearanceTests` | MUST. |
| D-ART-13 | Palette generation is local and cached with the artwork; it never triggers network I/O. | `ArtworkPalette`, `DiskArtworkCache` | MUST. |
| D-ART-14 | A palette change is published as a snapshot so all surfaces update together (main/mini/fullscreen). | `PlaybackService`, `AppBootstrap` | SHOULD. |

## Animated / living artwork

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-ART-15 | Artwork cross-fades when the track changes; the blend duration is the configured fade but bounded by the track/transition. Test vector: `duration(for: fade, currentID: "b", at: start+1) == 3`. | `PlaybackArtworkBlend`; `LivingArtworkTests` | SHOULD. |
| D-ART-16 | The blend identifies the *current* and *incoming* artwork; a stale blend for a replaced track is discarded. | `LivingArtworkTests` | MUST. Same generation-token rule as playback. |
| D-ART-17 | Living artwork animation is UI-only; it does not alter stored pixels or hashes. | `LivingArtworkTests` | MAY for Android. |

## Artist artwork plugins

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-ART-18 | Artist artwork providers are Lua plugins with the same archive/manifest limits as lyrics plugins (2 MiB archive, 256 entries, 1 MiB per file, 8 MiB total, 16 KiB manifest). | `docs/plugins/artist-artwork-provider.md`; `ArtistArtworkPluginService` | MUST. |
| D-ART-19 | Each provider declares `allowed_hosts`; image downloads are restricted to the manifest's image hosts (`upload.wikimedia.org`, `thumb.wikimedia.org` for the bundled Wikimedia provider). | `plugins/ArtistArtworkPlugins.bundle/wikimedia/plugin.json`; `docs/plugins/artist-artwork-provider.md` | MUST. |
| D-ART-20 | Provider search returns at most 50 artist candidates; an image fetch is at most 8 MiB. Search and fetch are separate host calls. | `docs/plugins/artist-artwork-provider.md` | MUST. |
| D-ART-21 | Provider order is persisted; installing a new provider appends it, removing one compacts order, and enable/disable does not reorder. | `ArtistArtworkPluginService`; `catalog/artist-artwork-plugins` | MUST. |
| D-ART-22 | Automatic artist-artwork fetch is opt-in per settings and writes into the same content-addressed cache; a manual selection wins over automatic. | `SQLiteMigration+V015`, `ArtistArtworkPluginService` | SHOULD. |
| D-ART-23 | The bundled Wikimedia provider prefers a MusicBrainz P18 image and falls back to a normal Wikipedia/Commons image; it requires MusicBrainz metadata (`requires_musicbrainz: true`). | `plugins/ArtistArtworkPlugins.bundle/wikimedia/plugin.json` | MUST for bundled parity. |
| D-ART-24 | Artist artwork candidates carry `artistName`, `externalID`, `imageURL`, `sourceURL`; the source page is required for attribution. | `Domain/Artwork/ArtistArtworkPlugins.swift` | MUST. Do not drop attribution. |
