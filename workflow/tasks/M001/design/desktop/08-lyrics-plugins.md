# Lyrics plugins and Lua runtime (`D-LPL`)

Sources: `Airmedy/Domain/Lyrics/LyricsPlugins.swift`,
`Airmedy/Application/Lyrics/LyricsPluginService.swift`, `LyricsPluginPorts.swift`,
`Airmedy/Infrastructure/Lyrics/{FileLyricsPluginStore,LyricsPluginArchive,LyricsPluginHTTP,LuaLyricsProvider,PlainHTTPPluginClient}.swift`,
`Airmedy/Infrastructure/Plugins/LuaPluginRuntime.swift`, `Packages/NativeLua/*`,
`plugins/**`, `docs/plugins/**`. Tests: `LyricsPluginTests` (1,949 lines),
`PlainHTTPPluginClientTests`.

## Packaging and installation

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LPL-01 | A plugin is a ZIP with `plugin.json` at the archive root plus a Lua entry file. | `docs/plugins/plugin.md` | MUST. |
| D-LPL-02 | Archive limits: ≤ 2 MiB compressed, ≤ 256 entries, ≤ 1 MiB per file, ≤ 8 MiB uncompressed total, manifest ≤ 16 KiB. Exceeding any limit rejects the archive. | `LyricsPluginArchive.swift`; `docs/plugins/plugin.md` | MUST. |
| D-LPL-03 | Rejected archive content: symlinks, path traversal (`..`), absolute paths, case-insensitive duplicate names, encrypted entries, ZIP64. | `LyricsPluginArchive`; `LyricsPluginTests` | MUST. Security boundary. |
| D-LPL-04 | Manifest required fields: `api_version` (int, must be 1), `type` (`lyrics`), `id`, `name`, `entry`, `allowed_hosts`, `formats`; optional `version`, `homepage`. | `LyricsPluginManifest.decode` | MUST. Missing/invalid fields reject the plugin with a message. |
| D-LPL-05 | The manifest `id` must equal the install directory name; mismatch is rejected. | `LyricsPluginManifest.decode(_:directoryName:)` | MUST. |
| D-LPL-06 | Installation stages files, validates the manifest and entry script, then publishes the directory atomically. A failed install leaves no partial plugin directory. | `FileLyricsPluginStore`, `LyricsPluginService` | MUST. |
| D-LPL-07 | Each installed plugin gets a persistent `.installation-id` file; reinstall over the same ID preserves it, and it is used to distinguish installations. | `LuaPluginFiles`; `LyricsPluginTests` (`ids[0]==ids[1]`, `ids[2]==ids[3]`) | MUST. |
| D-LPL-08 | Reinstalling a newer version replaces files but keeps the provider's position in the provider order. | `ArtistArtworkPluginService`/`LyricsPluginService`; `LyricsPluginTests` (`installed.map(\.version)`) | MUST. |
| D-LPL-09 | Removing a plugin deletes its directory and compacts the provider/format order; disabled ≠ removed. | `LyricsPluginService` | MUST. |
| D-LPL-10 | Formats not present in `LyricsFormat` are dropped from `supportedFormats`; a plugin with zero supported formats is still installable but never selected. | `LyricsPluginManifest.supportedFormats`, `D-DOM-26` | MUST. |

## Lua sandbox and runtime

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LPL-11 | Runtime is Lua **5.4.7**, statically compiled into `NativeLua`; script source ≤ 1 MiB. | `Packages/NativeLua`; `LuaPluginRuntime` | MUST if Lua compatibility is required. Android would need liblua 5.4.7 or an equivalent sandbox with identical host API. |
| D-LPL-12 | Per-call limits: 12 s wall clock, 64 MiB memory, 8 MiB Lua stack, 1 s manifest/script validation limit. | `LuaPluginRuntime` | MUST. |
| D-LPL-13 | A VM instruction hook aborts after 1000 instructions per slice so an infinite loop cannot hang the host; the hook also honors cancellation/deadline. | `NativeLua.c` | MUST. |
| D-LPL-14 | Sandbox removes `dofile`, `load`, `loadfile`, `require`, `collectgarbage`, `string.dump` (and package loading). Plugins cannot read files except declared resources. | `NativeLua.c` | MUST. |
| D-LPL-15 | Host API is exactly `host.request`, `host.json_decode`, `host.score`, `host.urlencode`, `host.base64_decode`, `host.html_unescape`, `host.normalize`, `host.clean_title`. Unknown host functions error. | `NativeLua.c`; `docs/plugins/plugin.md` | MUST. |
| D-LPL-16 | JSON decode limits: depth 16, nesting/keys 512, at most 8 headers; decoding returns nil/error rather than crashing on oversized input. | `NativeLua.c` | MUST. |
| D-LPL-17 | `host.request` allows only GET/POST, only hosts in `allowed_hosts` (exact host, case-insensitive), no arbitrary headers, and returns bounded bodies. | `LyricsPluginHTTP`, `PlainHTTPPluginClient` | MUST. |
| D-LPL-18 | Plugin HTTP: 10 s timeout, ≤ 1 MiB request and response body, at most 4 GET redirects, only `User-Agent`, `X-Client-Id`, `Content-Type` headers. | `LyricsPluginHTTP`, `PlainHTTPPluginClient`; `docs/plugins/plugin.md` | MUST. |
| D-LPL-19 | Plain HTTP/1.1 client: max 64 KiB headers, `Connection: close`, identity encoding; bodies framed by Content-Length, chunked encoding, or connection close. | `PlainHTTPPluginClient.swift` (`maxHeaderBytes = 64 << 10`) | MUST. ATS does not cover this client, so host policy is the only guard. |
| D-LPL-20 | Fetch may request up to 9 format variants; search returns at most 50 candidates. | `docs/plugins/plugin.md`; `LyricsProviderLookup` | MUST. |
| D-LPL-21 | A plugin call that times out is killed and reported as `plugin timed out`; the runtime object is discarded, not reused in a dirty state. | `LuaPluginRuntime`, `D-DOM-28` | MUST. |
| D-LPL-22 | Plugin return values are validated against the expected result schema; malformed returns are a provider failure, never a crash. | `LuaLyricsProvider` | MUST. |
| D-LPL-23 | Plugin execution is off the main thread and serialized per plugin instance; concurrent lookups cannot share one Lua state. | `LuaPluginRuntime` | MUST. |

## Bundled providers

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LPL-24 | `lrclib`: allowed host `lrclib.net`, formats `PLAIN_TEXT`, `LRC`; uses the public LRCLIB API for get/search. | `plugins/LyricsPlugins.bundle/lrclib/plugin.json`, `plugins/LyricsPlugins.bundle/lrclib/*.lua` | MUST. |
| D-LPL-25 | `lrc-red`: allowed host `lrc.red`, formats `LRC`, `TTML`, `PLAIN_TEXT`; validates ISRC with regex `^%u%u%w%w%w%d%d%d%d%d%d%d$` before ISRC lookup; converts TTML to the Apple TTML shape expected by the parser. | `plugins/LyricsPlugins.bundle/lrc-red/*` | MUST. |
| D-LPL-26 | Bundled providers ship as installable resources; they are not auto-enabled on first launch unless the default provider list includes them. Default list and format order are `LyricsPluginPreferences.defaultProviders` / `defaultFormats`. | `Airmedy/Domain/Lyrics/LyricsPlugins.swift` | MUST. |
| D-LPL-27 | Provider search results carry title, artist, album, duration and a provider-specific identifier; saving a result persists the parsed lyric, not the raw payload only. | `LyricsProviderLookup`, `LyricsService` | MUST. |
| D-LPL-28 | The plugin store is app-scoped; every window and the mini player read the same installed set and preferences. | `AppBootstrap`, `catalog/lyrics-plugins` | MUST. |
