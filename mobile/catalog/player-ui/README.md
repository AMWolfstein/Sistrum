# Player UI

The mini player keeps transport available while browsing. The fullscreen player adds artwork, metadata, seek and output controls, and inline Lyrics and Queue panels. Android owns its layout and gestures and renders the state published by the [playback service](../playback/README.md).

## Platform status

| Surface | Shared | Android |
| --- | --- | --- |
| Mini player | Current item and queue semantics | Floating or compact chrome, swipe up to open, swipe down to dismiss the mini player |
| Fullscreen layout | Platform-owned presentation | Phone, Square, and Wide |
| Queue | Active order and current track ID | Compose queue with drag handles |
| Output | System volume where the layout exposes it | System output switcher in Phone and Wide |
| Lyrics | Prepared lyrics and timeline | Auto-hide in Phone, optional screen-awake hold |
| Artwork | Local cover from the local library | Solid background or OpenGL ES Living artwork background animation, cropped cover or optional vinyl record in Square/player |

Living artwork is a moving background rendered from a **static** cover bitmap. Cover files themselves are static JPEG/PNG/WebP images; Sistrum has no animated-artwork file feature.

## Ownership and data flow

A queue drag previews a temporary order in the panel. On drop, Android sends the ordered track IDs to the playback service. The service applies the shared queue contract and publishes the result. Moving `t3` above the currently playing `t2` updates the active order and keeps `t2` selected. [Shared PlaybackQueue](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackQueue.kt)

```mermaid
flowchart LR
    Player["Compose player"] -->|"Track IDs and transport actions"| Controller["PlaybackController"]
    Controller --> Service["Android PlaybackService"]
    Service --> Queue["Shared PlaybackQueue"]
    Service -->|"Playback state and active order"| Player
```

| Owner | Responsibility |
| --- | --- |
| Android | [App](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/App.kt) owns fullscreen presentation and passes state and callbacks from [MainActivity](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt). [PlaybackController](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackController.kt) sends transport and queue commands to the service. |
| Both | The player sends Favorites changes through the local membership flow. Lyrics preparation and timing are shared, and Compose presents the resulting lines and available auxiliary tracks. [Favorites](../playlists/README.md#behavior) · [Lyrics panel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerLyricsPanel.kt) |

## Behavior

- **Transport.** Tap the mini player track area for fullscreen or use its play/pause button in place. Swipe the supported metadata region left for Next or right for Previous with haptic feedback. Buttons and swipes use the same playback commands. At the end of the queue with repeat off, Next can leave the same track paused at the beginning. [Playback commands](../playback/README.md#transport-and-queue-commands)
- **Metadata and Favorites.** Fullscreen shows the current title, artist, and available cover alongside player actions where the layout supports them. Tapping an empty star adds the current track to Favorites, and its menu action switches to Remove from Favorites. Track and queue menus use library metadata for Track Info, Find Lyrics, playlists, and linked album or artist destinations. [Library track actions](../library/README.md#track-info-and-context-actions) · [Android metadata](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerMetadata.kt)
- **Seek and audio quality.** Dragging seek previews a position and releasing commits it. The optional centered badge shows Lossy, Lossless, Hi-Res, or DSD. For example, 16-bit FLAC at 48 kHz shows Lossless and 24-bit FLAC at the same rate shows Hi-Res. Tapping the badge opens Track Info for the current track. [Quality mapping](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/domain/AudioQuality.kt) · [Android controls](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerControls.kt)
- **Queue.** Opening Queue positions it at the current track in active order. Playback advancing while the panel is open preserves the listener's viewport. Tap a row to select it, drag a handle to reorder, or use Shuffle and Repeat in the header. The closed Queue button shows one status glyph, with Shuffle taking precedence over Repeat. [Queue panel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerQueuePanel.kt)
- **Lyrics.** In layouts with auto-hide, five seconds without input on the controls collapses them and gives Lyrics more room. Holding a control suspends the timer. The reveal button brings the controls back and starts a fresh delay. Leaving Lyrics restores the controls. Screen-awake is a separate, off-by-default preference. For example, pausing playback releases the screen-awake request while the Lyrics panel stays open. [Auto-hide](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/LyricsControlsAutoHide.kt)
- **Artwork settings.** Solid uses a cover-tinted fallback surface. Living artwork defaults to Mesh Gradient and also offers Blurred. Changing Blurred → Solid → Living artwork restores Blurred. Mesh deforms cover-derived color through a moving mesh. Blurred animates layered copies of the cover through blur, color, and distortion passes. A separate full-screen artwork setting switches between Square and Vinyl record, a Living artwork switch controls the background behind lyrics, and the home-screen widget has its own enable switch and theme. [Playback preferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackPreferences.kt) · [Playback settings](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/PlaybackSettingsContent.kt)

## Android

### Adaptive layout

[FullScreenPlayer](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayer.kt) classifies the current window in dp after safe drawing insets and cutouts, before content padding and animation. Apply the following rules in order. For example, 359 × 800 uses Square, 1000 × 1000 uses Phone, and rotating 900 × 1200 to 1200 × 900 switches Phone to Wide. Compact landscape such as 839 × 400 uses Square. [Layout rules](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/AdaptivePlayerContent.kt)

| Safe window | Mode |
| --- | --- |
| Invalid or unmeasured dimensions | Phone |
| Width below 360dp | Square |
| Width ≥ 840dp, height ≥ 400dp, and width greater than height | Wide |
| Remaining landscape windows | Square |
| Remaining width ≥ 600dp and height ≥ 480dp | Phone |
| Remaining width-to-height ratio within 0.8–1.25 inclusive | Square |
| Remaining windows | Phone |

- **Phone.** Main centers the square cover in the space remaining above metadata and the bottom-aligned controls. The expanded cover pauses at 75% even while a new paused track loads. Lyrics and Queue use a compact header. At safe width ≥ 600dp and ratio ≥ 0.60, each side inset becomes 10% of the safe width across all three views. For a 600 × 900dp window this gives 60dp per side. Other Phone windows use 20dp. During a queue reorder the controls slide away and the Queue panel grows into their space. The list reserves that space after its last row, so its rows stay in place while the panel grows and shrinks. A row dropped partly behind the returning controls leaves the list still, and one they would hide completely scrolls back into view. During a scrub, the pending seek survives layout changes until the playback position confirms it. [Phone layout](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/PhonePlayerLayout.kt) · [Seek state](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/PlayerSeekState.kt)
- **Square.** Main places metadata and seek/transport above the fixed Lyrics and Queue footer, over cropped artwork with a 60% themed overlay. Tap the active panel to return to Main or the other panel to switch directly. The drag handle and footer stay available during queue reorder. Volume, output, and metadata More are omitted. Horizontal track swipes cover Main except where the pointer starts on the seek slider or a button's touch target, including disabled buttons and the quality badge. The exclusion lasts until release. In Lyrics and Queue, horizontal drags leave the current track unchanged. [Square layout](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/SquarePlayerLayout.kt) · [Fullscreen gestures](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerGestures.kt)
- **Wide.** The left column holds artwork, metadata, and controls. Horizontal track swipes start in its artwork or metadata area. The right column always shows Lyrics or Queue, so tapping its active button leaves it open. A missing selection displays Lyrics while keeping Main as the fallback on return to Phone or Square. Queue dragging stays in the right column and leaves the left controls available. Below 480dp safe height, artwork sits beside metadata above the controls. At 480dp and up, the equal columns share a centered group capped at 1280dp. The column gap grows from 0dp at 840dp width to 48dp at 1280dp and stays there. At 1280 × 720dp or larger, each vertical system inset gets only the padding needed to reach 32dp. For example, 20dp needs 12dp more and 36dp needs none. [Wide layout](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/WidePlayerLayout.kt)
- **Controls and lyrics sizing.** Phone and Wide reserve space for system volume and output in each panel's visible controls. At a safe width-to-height ratio ≥ 0.60 (using half width for Wide), the main gaps shrink from 16dp to 8dp and the volume-to-footer gap from 4dp to zero. Wide at safe height ≥ 480dp uses 28sp/38sp for the main lyrics line. Large Wide at ≥ 1280 × 720dp scales that typography by 1.6, giving 44.8sp/60.8sp. Other layouts use the standard headline style. [Control layout](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerControls.kt) · [Lyrics sizing](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerLyricsPanel.kt)

Swipe down or use Back to close fullscreen. A horizontal fullscreen swipe needs a predominantly horizontal drag of 52dp, or a fast flick of at least 28dp. Resize cancels in-flight gestures and dismisses context menus. Folding features reach the host, but the layout still uses the actual safe window without hinge partitioning. The app requests portrait below 600dp smallest width and respects user rotation from 600dp up. The `dev` flavor overlays the current mode name for resize checks. [Fullscreen host](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayer.kt) · [MainActivity](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt)

### Gestures and controls

The mini player also opens fullscreen interactively on a swipe up. Reversing the pull before release can return it to rest. A downward swipe clears the playback queue and dismisses the mini player, and a long press opens the current track menu without also opening fullscreen. The fullscreen title and artist are not a Track Info shortcut; tapping the quality badge opens Track Info for the current track. [MiniPlayer](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/MiniPlayer.kt) · [Track menu](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/TrackContextMenu.kt)

Phone Lyrics auto-hides its controls. Wide and Square keep their layout-specific controls visible. Android owns `FLAG_KEEP_SCREEN_ON` while the fullscreen Lyrics panel is visible, playback is playing, and the keep-screen-on preference is enabled, including an empty Lyrics panel. Leaving the panel or fullscreen, pausing, or turning off the setting clears the window flag. Wide's default Lyrics panel qualifies for the flag. [Fullscreen host](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayer.kt)

### Artwork rendering

Phone, Wide, and Square Lyrics/Queue can use Living artwork as an animated background. Square Main always uses the cropped cover and releases the Living renderer once the transition back to Main settles. Phone and Wide add a soft cover shadow with Living selected. With artwork blending enabled, the cover and fallback gradient blend over three seconds from the automatic audio crossfade's start. A two-second audio overlap ends one second before that visual blend. A Living renderer receives the incoming cover early and runs its own transition keyed by artwork path. Re-decoding the same file keeps the current transition. [Cover and backdrop](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerArtwork.kt) · [Transition clock](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackModels.kt)

Mesh samples a filtered 32 × 32 cover through a bicubic mesh and eases new covers in at a 500ms fade rate. Removing artwork fades Mesh to transparency. Blurred animates four cover sprites through Gaussian, color, and bulge passes and crossfades covers over one second. A missing cover keeps the last Blurred scene. Both styles draw into offscreen OpenGL ES framebuffers on a dedicated thread at 20% of view width and height and about 30 fps. Compose displays the latest immutable bitmap and applies stable achromatic dither at display resolution, keeping clipping and Haze transforms in its own draw graph. GL setup or render failure leaves the Solid fallback visible and preserves the saved style. [Renderer](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/LivingArtworkBackground.kt) · [Mesh and blurred scenes](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/LivingArtworkScenes.kt)

## Persistence and lifecycle

- Android stores background mode, style, blend, quality-badge, vinyl artwork, living-lyrics background, widget, and keep-screen-on preferences in DataStore (`playback_preferences` and widget preferences). Blend and quality badge default to on, and keep-screen-on defaults to off. An absent or unrecognized style resolves to Mesh. [Android preferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackPreferences.kt)
- Android scopes the saved queue and lyric viewport to the layout with `SaveableStateHolder`, preserving it across resize and Activity recreation. Layouts share the selected panel. Lyrics browsing state is scoped to the current track and text. Opening Queue sets its initial viewport once per panel opening. [Fullscreen host](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayer.kt)
- Android's Living renderer stops scheduling frames below lifecycle `STARTED` and releases the GL thread, framebuffers, and textures on disposal. If Android animations are disabled, cover fades settle before scheduling stops. [Renderer](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/LivingArtworkBackground.kt)

## Invariants

- The playback snapshot owns the current track and active queue order. Commit a queue edit through the playback API and preserve current track identity when rows move around it.
- Layout and panel changes preserve playback. Cancel transient drags and discard queue drops after the corresponding panel has closed or the presentation is gone.
- Keep the Android volume row and output switcher in the Phone and Wide control groups through resize. In Square Main, protect the slider and full button hit areas from track swipes.
- Track screen-awake requests and artwork render resources with the presenting UI. A settings change persists the user's choice even when the current layout or a renderer failure uses a fallback.

## Verification

Focused Android host tests exercise safe-window thresholds, orientation requests, seek confirmation, swipe classification, auto-hide timing, mesh and blurred scenes, and stable dither. Compose coverage in [AdaptivePlayerTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/navigation/AdaptivePlayerTest.kt), [FullScreenPlayerTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerTest.kt), [MiniPlayerTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/navigation/MiniPlayerTest.kt), [WidePlayerSwipeTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/navigation/WidePlayerSwipeTest.kt), [FullScreenPlayerArtworkTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/navigation/FullScreenPlayerArtworkTest.kt), and [LivingArtworkBackgroundTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/navigation/LivingArtworkBackgroundTest.kt) checks placement, panel and gesture interactions, theme variants, and artwork clipping.

```bash
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest \
  --tests '*AdaptivePlayerContentTest' --tests '*PlayerOrientationTest' \
  --tests '*FullScreenPlayerSeekTest' --tests '*FullScreenPlayerSwipeTest' \
  --tests '*FullScreenPlayerQueueStatusTest' --tests '*LyricsControlsAutoHideTest' \
  --tests '*LivingArtworkTest' --tests '*ArtworkDitherTest'
./mobile/gradlew -p mobile :androidApp:assembleDevDebugAndroidTest
```

Device checks cover GPU appearance and frame pacing during a cover blend, Haze clipping during panel motion, real window resizing and folding, system volume and route changes, and TalkBack. The connected device suite ran on an Android 15 ARM64 phone for the M002 local verification pass; manual GPU appearance and frame-pacing, folding, system volume and route, and TalkBack checks were not performed. [Mobile verification rules](../../AIRMEDY-MOBILE-REFERENCE.md#workflow-and-verification)
