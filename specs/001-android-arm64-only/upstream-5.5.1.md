# Upstream Mornye v5.5.0..v5.5.1 decisions (M001-TOR-003)

240 non-merge commits, oldest first: 52 taken, 29 adapted, 159 skipped.
Part 6 to 11 notes come from the part records. Skips outside the parts were classified by subject and touched files, then audited by reading code (152 commits); large new desktop blocks and their tests were not read line by line.

| Commit | Subject | Decision | Part | Note |
|---|---|---|---|---|
| 4907776 | chore: update AltStore source to v5.5.0 | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| c4de941 | feat(android-auto): show radio, podcasts and audiobooks | adapted | 1 | Android Auto radio, podcasts, audiobooks |
| c23cafa | fix(player): decode a full-bleed cover as tall as it is drawn | taken | 1 | full-bleed artwork decode width |
| 979b1e2 | fix(link): play a phone's network source songs on the desktop | skipped | - | Link |
| 2ab1b39 | fix(windows): draw with Skia on AMD graphics unless Impeller is asked for | skipped | - | Windows only |
| ce6b8ca | feat(podcasts): select several episodes to download | adapted | 1 | podcast multi-select, desktop paths dropped |
| de9e533 | feat(podcasts): save downloaded episodes to a chosen folder | adapted | 1 | episode folder setting + SAF picker, picker waits for and validates registered sources, fails closed |
| f1e924f | feat(mornye): let tab pages scroll under the status bar | adapted | 1 | status-bar see-through header |
| e4eba18 | fix(library): distinguish file formats when scanning NAS downloads | skipped | - | Network Storage only |
| 6141e7a | fix(android-auto): load Songs when the player has not started | adapted | 1 | Auto browser-start handler, lazy init, 50-song paging, audio_service changes, old MediaMetadataCompat arm dropped |
| 5e1029a | fix(windows): answer accessibility requests only for screen readers | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 544d911 | perf(network): read SMB files side by side on their own connections | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| c8b4145 | fix(android-auto): page large library menus so they finish loading | taken | 1 | 50-item folder paging |
| d2b8075 | fix(windows): include the common controls header by its real name | skipped | - | other platforms only |
| 51568b7 | feat(windows): color the native title bar like the app | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| af24507 | feat(appearance): add an option to hide the status bar | adapted | 1 | hide-status-bar setting and system-bars channel |
| 21da2ed | feat(player): add a switch for shuffling the Library with nothing queued | adapted | 1 | shuffle library when nothing queued |
| c9b473b | fix(autoplay): keep song choices close to the mood of the queue | taken | 1 | mood/Christmas-aware autoplay |
| 279bcd5 | fix(mornye): smooth the full-screen cover fade in Now Playing | taken | 2 | smooth the full-screen cover fade in Now Playing |
| a03d73b | fix(mornye): bring back the desktop Settings category list | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| a57f217 | feat(player): share or delete the playing song's file from its menu | skipped | 2 | desktop only |
| f691b67 | fix(windows): find screen readers by name and log the gate's answer | skipped | - | other platforms only |
| 2ff717e | fix(mornye): keep the capsule volume pill clear of More on a station | skipped | - | touches desktop files only |
| 10f4d35 | feat(mornye): suggested songs continue the song table on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| c1d8418 | fix(mornye): set a playlist's header as an album's on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 9a8f5a9 | fix(mornye): line up online playlists and suggestions on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 8aa74f0 | feat(mornye): set Home's own blocks on the page on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| df70e8d | feat(mornye): desktop Downloads page as a compact list | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 519efc6 | feat(mornye): lay out the extension Repo as a desktop catalog | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 9362ba5 | feat(mornye): set listening statistics as a desktop page | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 4592eca | feat(mornye): set the equalizer as a compact desktop page | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 88a233f | feat(mornye): lay Network storage out as a desktop file list | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| cb84e8b | feat(mornye): plain device and file change rows in the desktop Link sheets | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 02daa98 | fix(mornye): give Network storage the Downloads page's side inset | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| cb2da0b | feat(mornye): song info page as labeled rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| b793969 | feat(mornye): metadata editor fields as a form on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| a5d67c7 | fix(mornye): name a cancelled download on the desktop Downloads page | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| f511089 | feat(mornye): concerts read as desktop pages on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| db16922 | feat(mornye): song identification is a calm centered state on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| feefc39 | feat(mornye): favorite artists as a round photo grid on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| f3b4843 | feat(mornye): browse Library folders as a file list on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| f02e007 | feat(mornye): edit a playlist's order in compact rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 21d635d | feat(mornye): show first-run setup as a small panel on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 6346f22 | feat(mornye): show the update and notice prompts as alert panels on a computer | skipped | - | touches desktop files only |
| 91f6bd1 | feat(mornye): set Search in the desktop vocabulary on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| f73b58a | test(home): tap the labeled Play of Continue listening on a Mornye computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 36f372a | feat(mornye): set podcast episodes as compact desktop lists | skipped | - | desktop only |
| c81f5f5 | feat(mornye): set audiobook chapters as an album page list | skipped | 2 | desktop only |
| 8a6d53c | feat(mornye): set new releases as a desktop album grid | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| efc3183 | feat(mornye): lay Home's see-all pages out as grids on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 454ff01 | feat(mornye): say a failed source page in a gray line on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 387e7fe | feat(mornye): set incomplete albums as the Library album grid on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 5afb868 | refactor(search): drop an unused color option from the desktop result row | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 5b1045d | feat(mornye): show shared alerts as desktop alert panels on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 31b501b | feat(mornye): plain download choice sheets on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| e3ac42d | feat(mornye): plain playlist sheets on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 0139418 | feat(mornye): small speed and pitch panel on a computer | skipped | - | touches desktop files only |
| 76d2cda | feat(mornye): plain audio info panel on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 925a6e9 | feat(mornye): plain share and open-on panels on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| a63ad71 | fix(mornye): set a panel's title at 15 pt bold on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 402469b | refactor(mornye): one push button for desktop panels and alerts | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| f6bed08 | refactor(home): draw Home's desktop glyph buttons with the shared one | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| d753d38 | feat(mornye): continue setup's panel in the tutorial on a computer | skipped | - | touches desktop files only |
| 0877fb1 | feat(mornye): give the Rewind story window chrome on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 23ecf18 | feat(mornye): analysis and hi-res results as info window rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 25abd09 | feat(mornye): auto-fill and cover tiles in the info window form on a computer | skipped | - | desktop only |
| 187e162 | feat(mornye): hi-res batch check as a plain list on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 1477c0b | feat(mornye): conversion options as a labeled form on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 886f952 | fix(mornye): match the Convert and Save buttons to other desktop panels | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 401b133 | refactor(mornye): one bare glyph button for desktop pages | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 044fd1d | feat(mornye): set the network connection form as a labeled desktop form | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 89ef9f7 | feat(mornye): set Link transfers as Downloads rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| ca63e6f | feat(mornye): list audiobook folders as plain desktop rows | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 9b725a9 | feat(mornye): keep the song identification actions on one line | skipped | 2 | desktop only |
| c7d6b7f | feat(mornye): set the discography fetching dialog as a progress panel | skipped | 2 | desktop only); the phone progress dialog gained a test for counter, icon and cancel |
| 1249b4b | test(search): re-record the narrow Mornye desktop Search fingerprint | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| f72dcb9 | feat(mornye): metadata review as a plain labeled list on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| bc2742f | feat(mornye): metadata results as plain rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| caf4c9c | feat(mornye): re-enrich options as checked rows and a form on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 50cd8da | feat(mornye): duplicate copies as plain rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 80ea9a8 | fix(mornye): set a panel's note at 12 pt on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 498a968 | feat(mornye): set a panel's option rows small and ruled on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| bb2b233 | feat(mornye): lay the lyric card page out in two panes on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 210fda6 | feat(mornye): say empty and failed pages in a gray line on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 0751722 | feat(mornye): list audiobook network folders as plain desktop rows | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 727f76a | feat(mornye): set chapters and the Rewind period as small rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 81039c4 | feat(mornye): lyrics source picker as plain rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| c7d14fc | feat(mornye): lyrics timing as thin sliders on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 77529d3 | feat(mornye): cast picker states and Done button on a computer | skipped | - | desktop only |
| 97c3ad9 | feat(mornye): list extension repositories as plain desktop rows | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 93aacc3 | feat(mornye): add a station as a labeled form on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 7ff4c8e | feat(mornye): extension forms as compact rimmed fields on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 9c8dd56 | feat(mornye): service links as small ruled rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 562a7e8 | feat(mornye): say a song has no lyrics in a gray line on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 1635460 | feat(mornye): library filters as a pop-up form on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 786b5c0 | feat(mornye): CUE split tracks as plain rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| f0ed002 | feat(mornye): album notes in 13 pt with a More link on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| cd85e6a | feat(mornye): equalizer filter panel with thin sliders on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 97fa756 | feat(mornye): discography options as panel rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| e38b1f5 | feat(mornye): custom song order as ruled panel rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| f402bee | feat(mornye): edit lyrics in plain rows with capsules on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| ba78525 | feat(mornye): audio compare as a plain desktop panel on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 4e5b0db | feat(mornye): write a lyrics translation in plain rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 409f0e6 | feat(mornye): end the Rewind share panel in capsules on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| c17a493 | feat(mornye): make the selection bar compact on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 42abb85 | feat(mornye): draw filter chips as small scope capsules on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 360e7ea | test(mornye): drop an unused server count from the audiobook folder test | skipped | - | Network Storage or Link only |
| 0922870 | feat(mornye): ask with a check box in the playlist import alert on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 3edf8e9 | feat(mornye): list Library search results as small rows on a computer | taken | 11 | no stray separator for an album without an artist |
| 8776cb0 | feat(mornye): list radio genres and countries as plain rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 7986d4c | feat(mornye): list radio stations as small rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 2ef0e6f | feat(mornye): keep page search fields short on a computer | skipped | - | Network Storage or Link only |
| e5dba1e | feat(mornye): match Library search covers to its rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| de64f94 | feat(mornye): offer Library search retry as a push button on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| cb7bde8 | feat(mornye): size the loading station rows as desktop rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 5f6a51a | fix(mornye): set Library search covers in the album grid's text on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| efad1e2 | feat(mornye): size Library search shelf covers as the online search on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| ca3bbd4 | feat(mornye): lay Library search covers in the album grid's columns on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 75ddfa4 | feat(mornye): size the loading genre rows as plain rows on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 2cd8a12 | fix(l10n): write the lossless conversion notes without a dash | taken | 2 | lossless conversion notes without a dash |
| ecd9e81 | feat(desktop): open the sleep timer from the playing song's menu | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| ca5bede | feat(mornye): list the extension Repo as one list on a computer | skipped | - | touches desktop files only |
| d923c11 | feat(mornye): list the sleep timer's choices as small rows on a computer | skipped | - | touches desktop files only |
| 03a5a3a | feat(mornye): keep the Radio page search a short field on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| e1e192e | fix(desktop): open the Equalizer beside the sidebar from the song's menu | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 7d80249 | feat(mornye): lay the playing song's details as a desktop panel on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 49e26f6 | feat(mornye): keep the Podcasts search a short field on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 6ad8e3e | feat(mornye): search All Playlists from the toolbar on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| ca140be | feat(mornye): set All Playlists in the album grid on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 39e5995 | feat(mornye): say Home is empty as every page does on a computer | skipped | - | touches desktop files only |
| dc7f357 | fix(mornye): keep suggested songs under the playlist's columns on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| f9eacbe | feat(mornye): save a playlist's order from a capsule on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 8a770b2 | feat(mornye): set Radio's genre and country pickers as capsules on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 871cfa1 | fix(mornye): keep unsung lyrics readable on a light side panel | taken | 2 | keep unsung lyrics readable on a light side panel |
| 8c3ad42 | feat(mornye): keep the Songs table to songs on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 84af76e | fix(mornye): drop touch and hold from the order hint on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| b7f409f | feat(mornye): open the lyric card from the playing song's menu on a computer | skipped | - | touches desktop files only |
| 161b351 | fix(l10n): translate the computer's order hint into Indonesian and Turkish | skipped | 2 | desktop only |
| 92e353f | fix(mornye): show the lyrics editor's seek bar on a light sheet | adapted | 2 | lyrics editor seek bar on a light sheet |
| e35b7d0 | fix(l10n): translate suggested songs and the Time column into Indonesian | taken | 2 | Indonesian suggested songs and Time column |
| c0fc239 | fix(mornye): tint a computer's panels nearly solid | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| d9e6113 | feat(mornye): add a right-click menu to the sidebar's playlists | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 72a3eb5 | fix(mornye): draw a computer's panels without the lens | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| ba38a7d | feat(mornye): give a computer's Settings the desktop look | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| c932375 | fix(mornye): set a computer's Settings order lists as plain rows | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 411987c | fix(l10n): translate the remaining Indonesian strings | taken | 3 | remaining Indonesian strings |
| 0dfabce | fix(mornye): use the capsule for a computer's info and editor buttons | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| da113dd | feat(backend): let a host set the Song Link region ahead of a download | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 2ae06ef | fix(mornye): size a phone's Library list as the system's | taken | 3 | phone Library list sizing |
| cb1293b | fix(mornye): put a phone page's toolbar controls on glass | adapted | 3 | phone toolbar controls on glass |
| 289de72 | fix(mornye): set a phone's empty pages as the system's | taken | 3 | phone empty pages |
| 7804706 | fix(mornye): lower phone search fields and raise tab titles | taken | 3 | search fields and tab titles |
| 927ce0b | fix(mornye): lower and shorten the glass tab bar | adapted | 3 | lower, shorter glass tab bar |
| 9e7ad63 | fix(mornye): set the phone player's controls lower | taken | 3 | phone player controls lower |
| 621e93c | test: give the Mornye refresh page a ProviderScope | taken | 3 | ProviderScope in the refresh test |
| 14c6e5e | fix(mornye): keep a 20 pt page margin on phones | adapted | 3 | 20 pt page margin on phones |
| 65b10e6 | fix(mornye): lay out a phone album as the system's | adapted | 3 | phone album layout and footer |
| 086a8fc | feat(mornye): cross-fade tabs on phones | taken | 4 | cross-fade tabs on phones |
| 979bb4c | feat(mornye): grow the phone player out of the mini player | adapted | 4 | phone player grows out of the mini player |
| 20152f6 | feat(mornye): open album and playlist cards with a zoom on phones | adapted | 4 | zoom open for album and playlist cards |
| 1bdcb57 | fix(mornye): move a zoomed page aside under the next push | taken | 4 | zoomed page follow-ups |
| 7dcdece | fix(mornye): let a closing zoomed page go before it lands | taken | 4 | zoomed page follow-ups |
| 2c2bae4 | fix(mornye): keep a zoomed page still under the player | taken | 4 | zoomed page follow-ups |
| f33d7d5 | feat(mornye): keep page buttons in place on phones | adapted | 4 | page buttons stay in place |
| 2c34147 | fix(automix): log every beat alignment try | taken | 4 | log every automix beat alignment try |
| 1caa7c8 | feat(mornye): play the animated cover in the mini player | adapted | 11 | animated cover in the mini player |
| 3fbd086 | fix(metadata): open the player's artist by the Metadata Priority | taken | 4 | player's artist follows Metadata Priority |
| 7581f51 | fix(windows): filter accessibility queries before attaching the Flutter view | skipped | - | other platforms only |
| d59c87d | feat(player): support ALAC playback without a device decoder | adapted | 4 | ALAC playback without a device decoder, arm64 |
| 83e8a39 | fix(library): select all matching songs across pages | taken | 5 | select all matching songs across pages |
| f0ad817 | fix(linux): save playlist exports and backups with the file chooser | adapted | 11 | report export success only after sharing |
| 0acfde9 | fix(desktop): use Flutter engine fixes for D3D11 and Wayland | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 3d99677 | fix(linux): open Wayland windows and rescale them between monitors | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 67789ff | fix(link): prevent Android crashes when a nearby device disappears | skipped | - | Link |
| bb421c8 | fix(lyrics): normalize braille blanks before parsing (#1038) | taken | 5 | normalize braille blanks before parsing lyrics |
| b82bdfa | feat(lyrics): support OpenSubsonic word timing (#1039) | skipped | - | Network Storage or Link only |
| cadb33b | fix(link): report phone playback state after handoff (#1040) | skipped | - | Link |
| 51d2106 | feat(backup): carry listening history and recommendation learning | adapted | 5 | backup carries listening history and learning |
| 949e4ff | feat(lyrics): add AI/ML API as a lyrics translation provider | taken | 5 | AI/ML API lyrics translation provider |
| d7c150c | fix(library): sort disc and track numbers of 0 as missing | taken | 5 | disc and track numbers of 0 sort as missing |
| a00efb2 | feat(link): connect Link to playback devices | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| aa3ac3f | fix(link): rework the playback devices sheet | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| c5fe267 | feat(link): add public TLS addresses for paired hosts | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| b0826b3 | fix(link): rework the public address settings | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 17ff1b8 | feat(link): pair without a PIN on hosts that allow it | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 9a5bdd4 | fix(link): rework pairing without a PIN | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 01fede7 | fix(backend): stop file grants from recreating moved folders | taken | 5 | file grants no longer recreate moved folders |
| 9feaa26 | chore: bump version to 5.5.1 (182) | taken | 5 | version 5.5.1 (182) |
| 667d512 | fix(media): count only audio data in bitrate | adapted | 5 | bitrate counts only audio data |
| 7bc4b9b | feat(mornye): let the desktop Songs page go back to the earlier list | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 1d0f1f7 | feat(player): add a switch to stop when cleared from recent apps | adapted | 5 | switch to stop when cleared from recent apps |
| c6c1723 | fix(audio_service): keep the phone awake while a headset press waits for the next | taken | 5 | keep the phone awake while a headset press waits |
| 6d91275 | feat(android): control Direct USB DAC volume with the phone buttons | adapted | 6 | Direct USB DAC volume on the phone buttons |
| a716104 | feat(player): two panes on a foldable's inner screen | taken | 6 | two panes on a foldable's inner screen |
| 0d3860c | feat(artwork): match local song covers and animate them in the player | adapted | 6 | local song covers folder and animated covers |
| 2e2e35b | fix(artwork): use the current player visibility API | taken | 6 | current player visibility API |
| 792b021 | fix(webdav): use temporary names Nextcloud accepts | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 422c949 | fix(android): use the fallback renderer on the affected Redmi model | taken | 6 | fallback renderer on the affected Redmi model |
| a4fa1f3 | fix(automix): limit overlapping track gain with the equalizer enabled | taken | 6 | limit overlapping gain with the equalizer on |
| b001fb5 | fix(l10n): translate playback effect settings into simplified Chinese | taken | 6 | playback effect settings in simplified Chinese |
| 9e9e076 | fix(android): stop the download service before timeout cleanup | taken | 6 | stop the download service before timeout cleanup |
| 85881bf | fix(library): refresh Android downloads when the native worker finishes | taken | 6 | refresh downloads when the native worker finishes |
| b189b3a | fix(link): resolve Android backup entries against the desktop library | skipped | - | Link |
| d21d35a | fix(library): keep downloaded and scanned songs together on the same album | adapted | 6 | downloaded and scanned songs share one album |
| fdefd36 | fix(player): show the held volume level in percent | taken | 7 | held volume level in percent |
| 1be32bc | test(artwork): reuse the playlist snapshot for the source lookup | taken | 7 | reuse the playlist snapshot in the artwork test |
| 45bed17 | feat(mornye): offer the pre-5.5 pure black window on a computer | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| a7a43c3 | feat(mornye): album notes in the desktop header | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 5961d32 | fix(mornye): line up suggested songs under an album | skipped | 7 | desktop album table only |
| de1f775 | fix(audio_service): remove the notification as the service stops | taken | 7 | remove the notification as the service stops |
| d0fa24e | feat(library): show artists' own pictures and let people choose one | adapted | 7 | artists' own pictures, with a chooser |
| a7ff077 | feat(mornye): put the desktop Radio controls in one toolbar | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 0699bb4 | fix(search): box desktop top results and recents, drop stale results | adapted | 11 | drop stale search results under an empty field |
| 07a39d4 | feat(mornye): group desktop Settings rows in gray boxes | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| c405090 | feat(convert): add a 32-bit Ultra level to SoXR and show its rejection | taken | 7 | 32-bit Ultra level for SoXR |
| 68c0807 | fix(library): recognize M4A audio with a single-frame H.264 cover | taken | 7 | M4A audio with a single-frame H.264 cover |
| b016c70 | fix(library): leave the artist picture lookup off until turned on | taken | 7 | artist picture lookup off until turned on |
| fb496cc | feat(mornye): blend desktop Browse tiles into their cover | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 2e396af | fix(mornye): line album suggestions up with the disc headings | skipped | 7 | desktop album table only |
| 9cfde72 | perf(mornye): draw each Top Picks banner in one pass | taken | 7 | draw each Top Picks banner in one pass |
| 69b32db | perf(mornye): build sidebar playlist rows as they enter view | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 685640e | perf(mornye): animate only the changing playback clock digits | taken | 8 | animate only changing clock digits |
| 37083be | perf(player): index desktop mini player lyrics for line changes and seeks | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| f293456 | perf(library): reuse song ordering and table rows across selection changes | adapted | 8 | reuse song ordering and table rows across selection |
| c4247c4 | perf(search): share each Browse cover decode across both tile layers | skipped | 8 | tile has one cover layer here |
| 2170086 | perf(mornye): share the compact phone tab bar backdrop at rest | taken | 8 | share compact phone tab bar backdrop at rest |
| 60d6db8 | perf(mornye): stretch album artwork during paint | taken | 8 | stretch album artwork during paint |
| d42d125 | perf(player): reuse the track header while phone panels move | adapted | 8 | reuse track header while phone panels move |
| eb88718 | perf(library): map scan columns once per native import | taken | 8 | map scan columns once per native import |
| f407321 | perf(podcasts): reuse show metadata across playback position saves | taken | 8 | reuse show metadata across playback position saves |
| 5e3d006 | perf(android-auto): page album folders at the database | taken | 8 | page Android Auto album folders at the database |
| 84085fa | perf(store): build extension rows as they enter the viewport | taken | 11 | build extension rows as they enter the viewport |
| 63fd12d | perf(mornye): skip card measurements after a cancelled back swipe | taken | 8 | ported in part 4 |
| 071853a | perf(network): reuse the destination listing when preparing uploads | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
| 66b7374 | perf(home): mount Mornye phone shelves as they enter view | adapted | 9 | mount Mornye phone shelves as they enter view |
| 9ac85cc | perf(library): share the first artist picture index read | taken | 9 | share the first artist picture index read |
| 0e59beb | chore(release): date the 5.5.1 notes | skipped | 9 | changelog date only |
| 4752299 | Revert "fix(mornye): lower and shorten the glass tab bar" | taken | 9 | revert "lower and shorten the glass tab bar" |
| ae8aaff | Revert "fix(mornye): lower phone search fields and raise tab titles" | taken | 9 | revert "lower phone search fields and raise tab titles" |
| bb79645 | fix(windows): follow the output device and preserve volume in exclusive playback (#1060) | skipped | - | not Android: desktop, iOS, Network Storage, Link or release housekeeping |
