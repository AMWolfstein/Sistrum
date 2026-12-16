# App shell

The app shell owns the four root destinations, their navigation histories, and the persistent controls around each page. Android renders the shell in Compose and passes playback, library, and settings actions to the models that own those features. [Android App](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/App.kt)

## Platform status

| Contract | Shared | Android |
| --- | --- | --- |
| Root navigation | Home, Insight, Library, Settings | Compose stacks and floating glass navigation |
| Page chrome | Each shell reserves space for persistent controls | `StackPageLayout`, shared header, compact navigation with mini player |
| Appearance | System, Light, Dark, OLED, accent color | `AirmedyColors`, DataStore, app-level Reduce Transparency |
| Player presentation | Fullscreen presentation preserves page history | Shell overlay |

## Ownership and data flow

| Owner | Responsibility |
| --- | --- |
| [MainActivity](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt) | Collects model flows with lifecycle awareness, assembles destination and playback models, and handles platform effects such as opening a browser or the media output switcher. |
| [MainViewModel and AppUiState](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainViewModel.kt) · [AppIntent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/AppIntent.kt) | The ViewModel receives navigation and preference intents. `AppUiState` exposes the selected destination, stacks, detail IDs, appearance, and page state generations. |
| [AppDestinationModels](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/AppDestinationModels.kt) · [AppDestinationContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/AppDestinationContent.kt) · [AppNavigationMetadata](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/AppNavigationMetadata.kt) | Destination models carry feature state and callbacks. The content host selects and animates the page, forwards user scroll, and supplies layout padding. Metadata defines page titles and the direction of stack transitions. |

## Shared contract

The shell implements one navigation convention. For example, open Tracks in Library, visit Settings, then choose Library again. Tracks is still on top of the Library stack. Choosing Library once more while it is active returns that stack to its root. Search lives inside Library. Shell state and UI components stay in `androidApp`. [Android destinations](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/AppDestination.kt) · [Library root](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LibraryContent.kt) · [Mobile architecture](../architecture/README.md)

## Android

### Stack changes and insets

Tapping Tracks in Library emits an `AppIntent.OpenPage`. `MainViewModel` appends the page, publishes `AppUiState`, and the content host slides Tracks into view. A tab switch crossfades the page content while the shell retains its floating navigation. Back pops the active page and invalidates its cached UI state. For example, popping Album Details clears its selected album ID so reopening the page uses the new album. Back dismisses the fullscreen player first when it is open. [App](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/App.kt) · [MainViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainViewModel.kt) · [AppDestinationContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/AppDestinationContent.kt)

```mermaid
sequenceDiagram
    actor Listener
    participant Content as AppDestinationContent
    participant VM as MainViewModel
    participant Host as MainActivity
    participant Shell as App
    Listener->>Content: Tap Tracks on the Library root
    Content->>VM: Dispatch OpenPage(LibraryTracks) through host callback
    VM-->>Host: AppUiState with updated Library stack
    Host-->>Shell: Updated state and destination models
    Shell->>Content: Render LibraryTracks
    Content-->>Listener: Slide in Tracks below the header
```

Use `StackPageLayout`'s `contentPadding` for scrollable content. Its top padding accounts for the status bar and shared header. The shell supplies the bottom padding from the system navigation inset and the current chrome height. For example, the last row of a Tracks list can scroll above the mini player and floating tabs using the same padding as a Settings page. Long lists use `LazyColumn` or `LibraryVirtualList`. [StackPageLayout](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/StackPageLayout.kt) · [App](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/App.kt) · [LibraryVirtualList](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/LibraryVirtualList.kt)

### Floating navigation and scroll

The expanded bar is a 72dp capsule with a 36dp outer radius, a 4dp inset, and one 64dp selection pill with a 32dp radius. It floats above the navigation-bar safe area. The pill follows a horizontal drag and settles with a non-bouncy spring. On release, its center selects a new slot if it crossed into one. Returning to the original slot or canceling preserves the stack. Tapping the already selected tab still reselects it. [FloatingNavigationBar](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FloatingNavigationBar.kt)

With a mini player present, the content host forwards consumed user scroll to `NavigationChromeScrollAccumulator`. A continuous 24dp upward scroll compacts the chrome to 56dp. Scrolling down past the threshold or tapping the compact navigation expands it. The shell keeps the compact state when a page changes and resets it when the mini player goes away. The chrome geometry and content inset animate together. [App](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/App.kt) · [NavigationChrome](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/NavigationChrome.kt) · [Scroll accumulator](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/NavigationChromeScrollState.kt)

The content host supplies the Haze source. The bar samples it with the shared 16dp blur and full-resolution quality, adding the themed glass tint and a subtle `borderGlass` outline. Enabling Reduce Transparency removes the Haze source and renders glass with the opaque token. Keep backdrop blur on shell surfaces such as navigation and the header so individual scrolling rows stay inexpensive. [AppDestinationContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/AppDestinationContent.kt) · [LiquidGlass](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/LiquidGlass.kt) · [FloatingNavigationBar](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FloatingNavigationBar.kt) · [Appearance](../settings/README.md)

Use resource-backed labels, `MaterialSymbol` with the bundled Material Symbols Rounded font, and 48dp minimum touch targets. Give each expanded tab one accessible target with a localized label, tab role, and selected state. For example, the two foreground masks around the pill are visual layers while TalkBack encounters one Library tab. Keep ordinary state and color transitions restrained, around 200–300 ms when using a timed transition. [FloatingNavigationBar](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/navigation/FloatingNavigationBar.kt) · [MaterialSymbols](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/MaterialSymbols.kt) · [Mobile UI guidance](../../AIRMEDY-MOBILE-REFERENCE.md#interaction-and-accessibility)

## Appearance and reusable controls

The default primary is `#E11D48`, and users may choose a preset or custom accent color. System follows the effective OS light or dark scheme. OLED keeps Dark foregrounds and accent, sets app and player base backgrounds to black, and darkens card and glass surfaces. For example, changing from Dark to OLED keeps the selected accent while darkening the page underneath it. Android supplies `textMain` as Material's ambient content color so a plain dialog title is legible in Dark. [Android theme](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/theme/AirmedyTheme.kt)

Reuse a platform component before creating another. Pass display state and actions into reusable controls and keep screen-specific interactions with their feature.

| Need | Android |
| --- | --- |
| Page frame and list | [StackPageLayout, StackPageHeader, AirmedyBackButton](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/StackPageLayout.kt) · [LibraryVirtualList](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/LibraryVirtualList.kt) |
| Buttons, fields, and choices | `AirmedyIconButton`, `AirmedyPillButton`, `AirmedyTextField`, `AirmedyTrackSlider`, `Selection`, `RadioList`, and `TextHelper` in [ui/components](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components) |
| Rows and artwork | `TrackRow`, collection rows, `InsetListDivider`, `DetailHero`, `DiscCard`, and `AirmedyPlayingIndicator` in [ui/components](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components) |
| Dialog, sheet, and menu | `AirmedyDialog`, `AirmedyBottomSheet`, `AnchoredPopupMenu`, and feature context menus in [ui/components](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components) |

A context menu presents actions supplied by its caller. For example, Android's track menu sends one confirmation haptic when Add to favorites is chosen, then dispatches the change. Removing the favorite is quiet. [TrackContextMenu](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/components/TrackContextMenu.kt) · [Mobile UI guidance](../../AIRMEDY-MOBILE-REFERENCE.md#interaction-and-accessibility)

## Persistence and lifecycle

- Android stores `appearance.theme`, `appearance.primaryColor`, `appearance.language`, and `reduce_transparency` in DataStore. The mode values are `system`, `light`, `dark`, and `oled` (legacy `black` reads as OLED). Missing or unrecognized values resolve to System. Selecting OLED and relaunching restores OLED. [Android ThemePreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/settings/ThemePreferences.kt)
- Route histories live in the activity-scoped `MainViewModel`. Tab switching keeps them, and a fresh ViewModel starts on Home. Android saves the fullscreen visibility flag across Activity recreation and reapplies system bars when it restores an open player. [MainViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainViewModel.kt) · [App](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/App.kt)
- Android requests portrait below 600dp smallest screen width. At 600dp and above it uses the user's rotation setting. For example, a configuration at 599dp stays portrait and one at 600dp can rotate with user rotation enabled. [MainActivity](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt)

## Verification

- Android host coverage includes stack retention and page invalidation, scroll thresholds, theme and glass tokens, and the rotation boundary. [MainViewModelTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/MainViewModelTest.kt) · [ContentScrollDirectionTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/ui/navigation/ContentScrollDirectionTest.kt) · [AirmedyThemeTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/ui/theme/AirmedyThemeTest.kt) · [LiquidGlassTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/ui/components/LiquidGlassTest.kt) · [PlayerOrientationTest](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/PlayerOrientationTest.kt)
- Android Compose coverage exercises one accessible target per tab, pill drags into a new slot and release in the original slot, compact chrome across page changes, and legible dialogs and sheets. The context menu haptic test injects a recording feedback handler. Instrumented tests require device or emulator authorization and were not run for the M002 local verification pass. [AppNavigationTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/AppNavigationTest.kt) · [AirmedyBottomSheetTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/components/AirmedyBottomSheetTest.kt) · [TrackContextMenuHapticTest](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/components/TrackContextMenuHapticTest.kt)
- On Android hardware, check TalkBack, glass legibility and scroll smoothness with and without Reduce Transparency, and rotation around the 600dp boundary. [Mobile build and test setup](../build-and-release/README.md)

Focused Android host command from the repository root:

```bash
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest \
  --tests '*MainViewModelTest' --tests '*ContentScrollDirectionTest' \
  --tests '*AirmedyThemeTest' --tests '*LiquidGlassTest' --tests '*PlayerOrientationTest'
```
