# Bundled plugins

The plugins shipped inside every Sistrum Android build. Each `*.bundle` folder holds one directory per plugin with its `plugin.json` and `main.lua`.

| Bundle | Plugins | Packaged by |
| --- | --- | --- |
| `LyricsPlugins.bundle` | `lrc-red`, `lrclib` | Android Gradle `lyricsPluginAssets`, packaged as the APK asset folder `lyrics-plugins/` |
| `ArtistArtworkPlugins.bundle` | `wikimedia` | Android Gradle `artistArtworkPluginAssets`, packaged as the APK asset folder `artist-artwork/` |

Builds reference these folders directly; do not copy them into a platform tree. The apps look up bundles by their packaged asset folders at runtime (`lyrics-plugins`, `artist-artwork`), so keep the folder names. Plugin API and authoring: [docs/plugins](../docs/plugins/plugin.md).
