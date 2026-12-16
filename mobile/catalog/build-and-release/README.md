# Mobile build and release

Gradle assembles the Android APK from the Kotlin `sharedLogic` module and bundles the lyrics providers. Android is the only supported target and owns its install identity, version, and release workflow. [Mobile architecture](../architecture/README.md)

## Platform status

| Contract | Shared | Android |
| --- | --- | --- |
| Build inputs | JDK 21, Gradle wrapper, Kotlin logic, Lua sandbox, bundled lyrics providers | Android SDK and NDK, CMake, FFmpeg, Python with `fonttools` and `brotli` |
| Distribution | GitHub prereleases with `SHA256SUMS` | Signed `arm64-v8a` APK |
| Update channel | Public [release manifest](../../../releases/latest-release.json) and [shared version check](../../sharedLogic/src/commonMain/kotlin/me/misa198/airmedy/update/CheckForAppUpdate.kt) | `android.tag`, `android-vX.Y.Z`, `prod` flavor |

## Variants and install identity

| Platform | Variant | Install identity |
| --- | --- | --- |
| Android | `dev` | `me.misa198.airmedy.app.dev` |
| Android | `prod` | `me.misa198.airmedy.app` |

On Android, build types compose with the flavors. For example, `assembleDevDebug` uses the dev identity and `assembleProdRelease` uses the prod identity. Both can coexist with the legacy app IDs `me.misa198.airmedy` and `me.misa198.airmedy.dev` and do not migrate data from them. The Kotlin namespace stays `me.misa198.airmedy`. [Android build configuration](../../androidApp/build.gradle.kts) · [Mobile README](../../README.md)

## Local builds and native inputs

Install JDK 21 and use the checked-in Gradle wrapper. The app compiles Lua 5.4.7 through the shared `mobile/NativeLua` bridge and packages provider code from the root lyrics plugin bundle. [Wrapper pin](../../gradle/wrapper/gradle-wrapper.properties) · [Lua fetch script](../../../scripts/fetch-lua.sh) · [NativeLua](../../NativeLua/README.md) · [Provider bundle](../../../plugins/LyricsPlugins.bundle) · [Android build configuration](../../androidApp/build.gradle.kts)

### Android

Install Android SDK Platform 37.1, Build Tools 36.0.0, NDK `30.0.16248370`, CMake `3.22.1`, and Python 3 with `fonttools` and `brotli` for font subsetting. The app targets API 37 and supports API 31 or later. Set `sdk.dir` in `mobile/local.properties` before running the provisioning script. [Version catalog](../../gradle/libs.versions.toml) · [Local properties example](../../local.properties.example) · [Android CI](../../../.github/workflows/android-ci.yml)

Run from the repository root.

```sh
bash mobile/tools/provision.sh
./mobile/gradlew -p mobile :androidApp:assembleDevDebug
```

`provision.sh` fetches Lua 5.4.7 and builds FFmpeg 9.0.2 with fixed SHA-256 checks, and creates `mobile/build/provision-python` with `fonttools` and `brotli`. The FFmpeg script checks the pinned 9.0.2 source archive checksum and generates headers under `mobile/androidApp/build/ffmpeg/include` and shared libraries under `mobile/androidApp/src/main/jniLibs/arm64-v8a`. Missing artifacts stop CMake configuration. FFmpeg supplies the decoder, demuxer, and parser registry for local playback, with the file protocol and shared libraries enabled. The build excludes programs, encoders, muxers, filters, devices, network protocols, GPL components, and nonfree components. For attribution when distributing the LGPL build, provide the matching source archive, configure command, and any patches. [FFmpeg build script](../../../scripts/build-ffmpeg-android.sh) · [Provisioning script](../../tools/provision.sh) · [Android CMake configuration](../../androidApp/src/main/cpp/CMakeLists.txt) · [Mobile README](../../README.md)

### Optional Last.fm credentials

Android reads `LASTFM_API_KEY` and `LASTFM_API_SECRET` from the ignored `mobile/local.properties` first and uses the corresponding environment variable when a property is absent. A build without both values leaves Last.fm Connect disabled. [Android local properties example](../../local.properties.example) · [Android build configuration](../../androidApp/build.gradle.kts) · [Mobile README](../../README.md)

## Versions and workflow ownership

The Android bump script accepts a three-part `X.Y.Z` value and increments the build counter by one. For example, from the checked-in Android `2.0.1` (15), the command below produces `2.0.2` (16). Use the script for a local bump. [Android version settings](../../androidApp/build.gradle.kts) · [Android bump script](../../../scripts/bump-mobile-version.sh)

```sh
bash scripts/bump-mobile-version.sh 2.0.2
```

| Stage | Android |
| --- | --- |
| CI | Shared host tests, Android update unit tests, and a dev debug APK on `ubuntu-26.04`. [Android CI](../../../.github/workflows/android-ci.yml) |
| Build | Manual build uploads a dev debug APK, a signed prod release APK, or both as workflow artifacts on `ubuntu-26.04`. [Android Build](../../../.github/workflows/android-build.yml) |
| Tag | Runs on `master`, accepts 2.0.0 onward, commits the bump and creates `android-vX.Y.Z`. Published 1.x releases keep `mobile-vX.Y.Z`. [Android Tag](../../../.github/workflows/android-tag.yml) |
| Release | Builds from the tag on `ubuntu-26.04`, verifies the signed APK, and publishes it as a prerelease. [Android Release](../../../.github/workflows/android-release.yml) |

## From tag to app update

```mermaid
flowchart LR
    A["Android Tag"] --> B["Version commit and android-vX.Y.Z tag"]
    B -->|Explicit dispatch| C["Android Release builds and verifies APK"]
    C --> D["GitHub prerelease with APK and SHA256SUMS"]
    D -->|Manual dispatch after upload| E["Bump Landing Download Version with mobile enabled"]
    E --> F{"Published release has an uploaded APK?"}
    F -->|Yes| G["Update android.tag in release manifest"]
    F -->|No| H["Fail without updating manifest"]
```

The Android Tag workflow explicitly dispatches Android Release because it creates tags with `GITHUB_TOKEN`. For example, Android Tag for `2.0.1` dispatches Android Release on `android-v2.0.1`. Release assembles `prodRelease` with the configured keystore and verifies the signature, checks for a non-test APK and bundled arm64 FFmpeg, then publishes `Airmedy-mobile-android-v2.0.1.apk` and `SHA256SUMS`. The workflow verifies its checksum file before upload and calls the changelog workflow after publication. [Android Release](../../../.github/workflows/android-release.yml) · [Changelog workflow](../../../.github/workflows/changelog.yml)

After upload, run **Bump Landing Download Version** with `mobile` enabled. It reads the version from `master` and requires a published release with an uploaded APK for that exact tag. Published prereleases qualify because Android Release publishes prereleases. For example, while the APK for `android-v2.0.1` is missing, `android.tag` stays at the previously published version. After the APK is uploaded, the workflow can set `android.tag` to `android-v2.0.1` and update the landing download version. Installed apps evaluate their channel at startup. [Publication workflow](../../../.github/workflows/landing-download-version.yml) · [Publication script](../../../scripts/publish-download-versions.cjs) · [Release manifest](../../../releases/latest-release.json) · [App updates](../app-update/README.md)

## Verification

For build or release changes, run the checks for the affected workflow. After preparing the native inputs, the shared host tests, Android update unit tests, and dev debug assembly cover shared rules and APK integration. [Android CI](../../../.github/workflows/android-ci.yml)

```sh
bash mobile/tools/provision.sh
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest --tests 'me.misa198.airmedy.update.*'
./mobile/gradlew -p mobile :androidApp:assembleDevDebug
```

For manifest changes, run `node --test scripts/publish-download-versions.test.cjs`. **Bump Landing Download Version** runs this suite before publishing. The suite covers selected channels, acceptance of published prereleases with an uploaded APK, and rejection of missing, draft, or APK-less releases. For packaged releases, verify the published checksum with `shasum -a 256 -c SHA256SUMS` beside the downloaded asset. A device installation checks the Android upgrade under the same signing identity. A startup check from an older installed version exercises update discovery after the manifest points to the new asset. [Publication tests](../../../scripts/publish-download-versions.test.cjs) · [Shared update tests](../../sharedLogic/src/commonTest/kotlin/me/misa198/airmedy/update/CheckForAppUpdateTest.kt)
