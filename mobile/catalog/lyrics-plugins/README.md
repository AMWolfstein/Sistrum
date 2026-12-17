# Lyrics plugins

Sistrum for Android installs and runs Lua lyrics providers that implement API v1. The shared `LyricsPluginService` owns provider management and lookup. Android supplies files, preferences, and transport. [Lyrics](../lyrics/README.md) covers when playback requests a lookup, how Find Lyrics uses the results, and what happens to the saved lyric.

## Shared contract

| Component | Responsibility |
| --- | --- |
| `LyricsPluginService` | Serializes management, selects enabled providers, bounds lookup work, and ranks variants. |
| `LyricsPluginStore` | Inspects built-in and installed providers, validates and publishes ZIP installs, and removes installed files by manifest ID. |
| `LyricsPluginSettings` | Reads and saves the ordered provider IDs with enabled flags and the global format order through the shared preference codec. |
| `LyricsPluginProvider` | Runs a validated script for fetch or search and returns variants with explicit format and credit. |

[Shared service, ports, and preferences](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginService.kt)

### Lookup and ranking

```mermaid
sequenceDiagram
    autonumber
    participant Caller as Playback lyrics service
    participant Service as LyricsPluginService
    participant Settings as LyricsPluginSettings
    participant Store as LyricsPluginStore
    participant Provider as LyricsPluginProvider
    Caller->>Service: Fetch with track metadata and acceptance check
    Service->>Settings: Read enabled providers and priorities
    Service->>Store: Inspect enabled providers
    Store-->>Service: Validated providers and declared formats
    Service->>Provider: Run lookup with up to three providers active
    Provider-->>Service: Variants that match their declared formats
    Service->>Service: Apply PrepareLyrics acceptance check
    alt Accepted results
        Service-->>Caller: Ranked variants
    else Clean miss
        Service-->>Caller: Empty list
    else Failure with no accepted result
        Service-->>Caller: LyricsPluginException
    end
```

- Fresh settings enable lrc.red ahead of LRCLIB. Format priority defaults to **TTML → LQE → LYS → YRC → QRC → SPL → LRC → LYL → plain text**. Format wins before provider order. For example, LRCLIB's LRC outranks lrc.red's plain text by default. If both return LRC, lrc.red wins the tie until the provider order changes. Formats can be reordered, and every supported format participates. [Shared ranking and defaults](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginService.kt) · [lrc.red manifest](../../../plugins/LyricsPlugins.bundle/lrc-red/plugin.json) · [LRCLIB manifest](../../../plugins/LyricsPlugins.bundle/lrclib/plugin.json)
- The Android Lua adapter requires nonblank content and a manifest-declared format. Fetch allows at most one variant per format. It discards content that fails the shared format check before ranking. For example, a QRC result labeled LYL is dropped while a correctly labeled QRC variant stays eligible. Automatic fetch also requires successful preparation through `PrepareLyrics`. [Android Lua runtime](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LuaPluginRuntime.kt) · [PrepareLyrics](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lyrics/PrepareLyrics.kt)
- Lookup has a 34-second budget, runs up to three providers concurrently, and gives each provider call 12 seconds. Fetch stops scheduling more work and cancels active calls when their declared formats cannot improve the best accepted result. Search collects available candidates and rechecks priorities before sorting, falling back to the initial preferences if the reread fails. A provider failure or lookup timeout preserves results already collected. For example, an accepted LRC survives another provider timing out, while a lookup with only a timeout reports an error. Caller cancellation discards the lookup. [Lookup and failure tests](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginServiceTest.kt)

### ZIP installation

1. **Select the root.** A root-level `plugin.json` and `main.lua` take precedence. Otherwise exactly one first-level folder must contain both files. For example, `Provider/plugin.json` and `Provider/main.lua` select `Provider/`. Two equally eligible wrappers or a pair nested two levels deep fail.
2. **Validate the archive and manifest.** The Android reader checks central-directory ZIP entries, local headers, paths, sizes, and CRC-32. It accepts stored or deflated files, rejects unsafe paths, symlinks, and case-insensitive duplicate file names, and skips `__MACOSX/` and `.DS_Store` metadata. Limits are 2 MiB per ZIP, 256 entries, 1 MiB per file, 8 MiB expanded in total, and 16 KiB for the selected manifest. The manifest requires API version `1`, type `lyrics_provider`, entry `main.lua`, a valid provider ID, exact lowercase hosts, and supported, distinct formats. If present, `version` is a nonblank string. The built-in IDs `lrc-red` and `lrclib` are reserved.
3. **Stage and publish.** The store validates the staged script offline and renames the directory into place. An existing destination causes install to fail. The service appends a new provider enabled at the end. If an ID is already in preferences but its files are missing, reinstalling preserves its position and enabled flag.

[Android archive and store](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/AndroidLyricsPlugins.kt) · [Bundled plugins](../../../plugins/LyricsPlugins.bundle) · [NativeLua bridge](../../NativeLua/README.md)

### Lua and HTTP

Android packages lrc.red and LRCLIB from the root bundle and compiles the mobile `NativeLua` C bridge. Each validation or lookup uses a fresh Lua state with a 64 MiB Lua allocation limit. Validation has one second and disables HTTP. Lookup uses the provider's 12-second deadline. The native instruction hook checks for timeout or cancellation, and cancellation can interrupt an active request. [Bundled plugins](../../../plugins/LyricsPlugins.bundle) · [NativeLua bridge](../../NativeLua/README.md)

`host.request` uses OkHttp for HTTPS and `PlainHttpPluginClient` for permitted plain HTTP. HTTP(S) requests and redirected targets must match a declared host exactly, with no URL credentials or explicit port; lyrics plugins may use HTTP or HTTPS on declared hosts. GET takes no body. POST, PUT, PATCH, and DELETE can send up to 1 MiB. The Lua header allowlist is `User-Agent`, `X-Client-ID`, and `Content-Type`. The transport caps responses at 1 MiB and allows up to 10 seconds within the Lua deadline. GET can follow up to four checked redirects. For example, a PATCH receiving 307 returns that status and body to Lua after one request. [Android HTTP adapter](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginHttp.kt) · [Plain HTTP client](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/PlainHttpPluginClient.kt) · [Plugin network API](../../../docs/plugins/plugin.md#lua-runtime-and-network-access)

## Android

`AirmedyApplication` provides the process-scoped service. Gradle packages the bundled manifests and scripts as assets. The Lua runtime loads the C bridge through JNI and uses OkHttp for `host.request` and `PlainHttpPluginClient` for plain HTTP. For example, LRCLIB's bundled script is read from the `lyrics-plugins/lrclib/` asset directory. [Application](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/AirmedyApplication.kt) · [Gradle packaging](../../androidApp/build.gradle.kts) · [JNI bridge](../../androidApp/src/main/cpp/lyrics_plugin_jni.cpp)

In Settings → Integration → Lyrics, hold a grip to lift its row, then drag to reorder providers or formats; a confirm haptic marks the lift and each row the dragged row passes, and moving before the hold completes scrolls the page. While a row is held the page does not scroll, so lifting the finger cannot fling it. Rows keep their identity across a drop, so the page keeps its scroll position, and the card shows the dropped order at once instead of redrawing the old order until the new one arrives. Saving a switch or a new order keeps the controls enabled; actions sent before the save finishes are ignored, and install, removal, and reload still disable the cards. Toggle individual providers, or swipe an installed provider to reveal Delete. The rows show the provider type and any available manifest version and homepage. **Install plugin** opens the system file picker. For example, turning LRCLIB off leaves it visible in Settings and skips it on the next lookup. [Provider and format cards](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/LyricsPluginCards.kt) · [Settings ViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginSettingsViewModel.kt) · [IntegrationContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/IntegrationContent.kt)

## Persistence and lifecycle

| State | Android |
| --- | --- |
| Installed provider files | `filesDir/plugins/lyrics/<id>/`. [Android store](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/AndroidLyricsPlugins.kt) |
| Provider and format priorities | App database `app_settings` row (`lyrics_providers`, `lyrics_format_order`), with one-time import from legacy `lyrics` DataStore keys. [Android settings adapter](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/AndroidLyricsPlugins.kt) · [LocalLibraryRepository](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/library/storage/LocalLibraryRepository.kt) |

- One random `.installation-id` UUID under the plugin root is shared by all providers on that app installation. Removing one provider leaves the UUID available to the remaining providers. Store inspection validates the expected files without following symlinks for installed providers. For example, a missing installed script is reported as Missing, while a malformed manifest is Invalid.
- Android imports the legacy `enable_lrclib` setting when plugin preferences are first read. A legacy value of `false` therefore starts LRCLIB disabled if no saved preferences exist yet. Saved format order is preserved and newly supported formats are appended in default order. For example, a saved order beginning with LRC stays LRC-first after an upgrade. [Preference codec tests](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginPreferencesCodecTest.kt)
- Once publishing or removal starts, caller cancellation lets the management operation finish. If an install publishes files but cannot save the new preference, the service attempts to remove the installed files and reports the failure. Removal deletes the files first. If saving the updated order fails, the provider can remain listed as Missing. A preference change affects subsequent lookups. Saved lyrics remain available through the [lyrics cache](../lyrics/README.md#persistence-and-lifecycle). [Management failure tests](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginServiceTest.kt)

## Invariants

- Manifest ID identifies the installed folder and the preference entry. Built-in IDs can be disabled or reordered and remain in preferences.
- Validate archives, manifests, results, and every HTTP destination at the platform boundary. Keep lookup scheduling and ranking in `LyricsPluginService`.
- Preserve the chosen variant's explicit format and credit when handing it to playback or Find Lyrics. [Android lookup](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lyrics/AndroidLyricsService.kt)
- The plugin author guide is [docs/plugins/plugin.md](../../../docs/plugins/plugin.md). It defines provider packaging and the Lua API. Each installation runs providers directly using its own settings and installation ID.

## Verification

Run the shared tests from the repository root. They cover order, legacy preferences, management rollback, concurrency limits, partial results, and cancellation.

```bash
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest \
  --tests 'com.amwolfstein.sistrum.lyrics.LyricsPlugin*Test'
```

To exercise the real Lua JNI bridge with fake provider HTTP and the Android HTTP adapter over loopback, build the host JNI libraries and run the app host test. Use `libsistrum_lyrics.so` on Linux. [Android adapter tests](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/lyrics/AndroidLyricsPluginsTest.kt) · [Parity bridge tests](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/parity/plugins/LyricsPluginsParityTest.kt)

```bash
bash scripts/fetch-lua.sh mobile
cmake -S mobile/androidApp/src/main/cpp -B mobile/build/host-jni
cmake --build mobile/build/host-jni --parallel 4
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest \
  --tests com.amwolfstein.sistrum.lyrics.AndroidLyricsPluginsTest \
  -PlyricsHostLibrary=build/host-jni/libsistrum_lyrics.so -PhostJniDir=build/host-jni
```

On an authorized device, use a known-valid ZIP to verify picker access, priority changes after relaunch, removal, and Find Lyrics. The connected device suite ran on an Android 15 ARM64 phone for the M002 local verification pass; these manual plugin steps were not performed. [Android plugin controls test](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/screens/IntegrationContentTest.kt) · [Plugin installation ID test](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/lyrics/LyricsPluginInstallationIdTest.kt)
