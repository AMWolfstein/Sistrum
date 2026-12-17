# Mobile build and release

Gradle assembles the Android APK from the `sharedLogic` library and bundles the lyrics and artist artwork providers. Android is the only supported target and owns its install identity, version, and release workflow. [Mobile architecture](../architecture/README.md)

## Platform status

| Contract | Shared | Android |
| --- | --- | --- |
| Build inputs | JDK 21, Gradle wrapper, shared Kotlin logic | Android SDK and NDK, CMake, FFmpeg, Python with `fonttools` and `brotli` |
| Distribution | — | Signed `arm64-v8a` APK published as a GitHub prerelease with `SHA256SUMS` |
| Update channel | Public [release manifest](../../../releases/latest-release.json) and [shared version check](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/update/CheckForAppUpdate.kt) | `android.tag`, `android-vX.Y.Z`, `prod` flavor |

## Variants and install identity

| Variant | Install identity |
| --- | --- |
| `dev` | `com.amwolfstein.sistrum.dev` |
| `prod` | `com.amwolfstein.sistrum` |

Build types compose with the flavors. `assembleDevDebug` uses the dev identity and `assembleProdRelease` uses the prod identity. Both use the Kotlin namespace `com.amwolfstein.sistrum`, and they can coexist with each other and with legacy Airmedy app IDs. They do not migrate data from legacy IDs. [Android build configuration](../../androidApp/build.gradle.kts) · [Mobile README](../../README.md)

## Local builds and native inputs

Install JDK 21 and use the checked-in Gradle wrapper. The app compiles Lua 5.5.1 through the shared `mobile/NativeLua` bridge and packages provider code from the root plugin bundles. [Wrapper pin](../../gradle/wrapper/gradle-wrapper.properties) · [Lua fetch script](../../../scripts/fetch-lua.sh) · [NativeLua](../../NativeLua/README.md) · [Lyrics bundle](../../../plugins/LyricsPlugins.bundle) · [Artist artwork bundle](../../../plugins/ArtistArtworkPlugins.bundle) · [Android build configuration](../../androidApp/build.gradle.kts)

Install Android SDK Platform 37.2, Build Tools 37.0.0, NDK `30.0.16248370`, CMake `4.1.2`, and Python 3 with fontTools and brotli for font subsetting. The app targets API 37 and supports API 31 or later. Set `sdk.dir` in `mobile/local.properties` before running the provisioning script. [Version catalog](../../gradle/libs.versions.toml) · [Local properties example](../../local.properties.example) · [Android CI](../../../.github/workflows/android-ci.yml)

Run from the repository root:

```sh
bash mobile/tools/provision.sh
./mobile/gradlew -p mobile :androidApp:assembleDevDebug
```

`provision.sh` fetches Lua 5.5.1 and builds FFmpeg 9.1 with fixed SHA-256 checks, and creates `mobile/build/provision-python` with fontTools and brotli. The FFmpeg script checks the pinned 9.1 source archive checksum and generates headers under `mobile/androidApp/build/ffmpeg/include` and shared libraries under `mobile/androidApp/src/main/jniLibs/arm64-v8a`. Missing artifacts stop CMake configuration. FFmpeg supplies the decoder, demuxer, and parser registry for local playback, with the file protocol and shared libraries enabled. The build excludes programs, encoders, muxers, filters, devices, network protocols, GPL components, and nonfree components. For attribution when distributing the LGPL build, provide the matching source archive, configure command, and any patches. [FFmpeg build script](../../../scripts/build-ffmpeg-android.sh) · [Provisioning script](../../tools/provision.sh) · [Android CMake configuration](../../androidApp/src/main/cpp/CMakeLists.txt) · [Mobile README](../../README.md)

### Optional Last.fm credentials

Android reads `LASTFM_API_KEY` and `LASTFM_API_SECRET` from the ignored `mobile/local.properties` first and uses the corresponding environment variable when a property is absent. A build without both values leaves Last.fm Connect disabled. [Android local properties example](../../local.properties.example) · [Android build configuration](../../androidApp/build.gradle.kts) · [Mobile README](../../README.md)

## Versions and workflow ownership

The Android bump script accepts a three-part `X.Y.Z` value and derives the version code as `major * 10000 + minor * 100 + patch`. For example, from the checked-in Android `1.0.0` (10000), the command below produces `1.0.1` (10001). Use the script for a local bump. [Android version settings](../../androidApp/build.gradle.kts) · [Android bump script](../../../scripts/bump-mobile-version.sh)

```sh
bash scripts/bump-mobile-version.sh 1.0.1
```

| Stage | Android |
| --- | --- |
| CI | Shared host tests, Android update unit tests, and a dev debug APK on `ubuntu-26.04`, triggered by pushes and pull requests to `main` (documentation paths are excluded). [Android CI](../../../.github/workflows/android-ci.yml) |
| Build | Manual dispatch builds a dev debug APK, a signed prod release APK, or both, and uploads them as `Sistrum-android-dev-debug-arm64` and `Sistrum-android-prod-release-arm64` artifacts on `ubuntu-26.04`. [Android Build](../../../.github/workflows/android-build.yml) |
| Tag | Runs on `main`, accepts `1.0.0` onward, bumps and commits the version when needed (or tags the current commit when it already matches), and creates `android-vX.Y.Z`. [Android Tag](../../../.github/workflows/android-tag.yml) |
| Release | Builds from the tag on `ubuntu-26.04`, verifies the signed APK, publishes it as a prerelease with `SHA256SUMS`, updates the release manifest, and calls the changelog workflow. [Android Release](../../../.github/workflows/android-release.yml) |
| Changelog | Updates `mobile/CHANGELOG.md` and published release notes using a GitHub App token; can backfill with `tag: all`. [Publish Changelog](../../../.github/workflows/changelog.yml) · [Script](../../../scripts/publish-changelog.cjs) |

Required repository secrets are documented in [.github/SECRETS.md](../../../.github/SECRETS.md).

## From tag to app update

```mermaid
flowchart LR
    A["Android Tag"] --> B["Version commit and android-vX.Y.Z tag"]
    B -->|Explicit dispatch| C["Android Release builds and verifies APK"]
    C --> D["GitHub prerelease with APK and SHA256SUMS"]
    D --> E["Update releases/latest-release.json on main"]
    E --> F["Installed production apps compare android.tag at startup"]
```

Android Tag explicitly dispatches Android Release because tags created with `GITHUB_TOKEN` do not trigger other workflows. For example, Android Tag for `1.0.1` dispatches Android Release on `android-v1.0.1`. Release assembles `prodRelease` with the configured keystore, checks that the APK is not marked `testOnly`, verifies it with `apksigner`, checks for bundled arm64 FFmpeg and no `x86_64` native libraries, then publishes `Sistrum-mobile-android-v1.0.1.apk` and `SHA256SUMS`. After publication, the workflow runs `scripts/publish-android-release.cjs`, which advances `releases/latest-release.json` on `main` only when the release is published and has an uploaded APK. It then calls the changelog workflow. [Android Release](../../../.github/workflows/android-release.yml) · [Manifest publisher](../../../scripts/publish-android-release.cjs) · [Release manifest](../../../releases/latest-release.json) · [App updates](../app-update/README.md)

The checked-in manifest points at `android-v1.0.0`, but no `android-v1.0.0` tag or GitHub release exists yet, so update checks find no published release until the release workflow runs. Remote workflow runs and signed release builds have not been executed. A local unsigned prod release build of `1.0.0` measured 11,518,503 bytes (10.98 MiB) with arm64-v8a native libraries and compressed native libraries and dex; that packaging cuts download size but adds roughly 17 MB of extracted libraries and dex to installed app storage compared with storing them uncompressed. The connected device suite ran on an Android 15 ARM64 phone for the M002 local verification pass. Full lint did not complete in that pass: it was stopped after about 5 hours with no report.

## Verification

After preparing the native inputs, run shared host tests, the Android update unit tests, and dev debug assembly:

```sh
bash mobile/tools/provision.sh
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest --tests 'com.amwolfstein.sistrum.update.*'
./mobile/gradlew -p mobile :androidApp:assembleDevDebug
```

For release-manifest publication changes, run the Node test suite:

```sh
node --test scripts/publish-android-release.test.cjs
```

For packaged releases, verify the published checksum with `shasum -a 256 -c SHA256SUMS` beside the downloaded asset. A device installation checks the Android upgrade under the same signing identity. A startup check from an older installed version exercises update discovery after the manifest points to the new asset. [Publication tests](../../../scripts/publish-android-release.test.cjs) · [Shared update tests](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/update/CheckForAppUpdateTest.kt)
