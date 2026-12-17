# App updates

Sistrum checks for a newer published Android release at startup and shows its version and GitHub release notes once per version. The shared use case decides eligibility, while Android owns HTTP, notice history, and presentation. [CheckForAppUpdate](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/update/CheckForAppUpdate.kt)

## Platform status

| Contract | Shared | Android |
| --- | --- | --- |
| Startup gate | The host starts the check | `prod` flavor (including `prodDebug`), using `BuildConfig.VERSION_NAME` |
| Release channel | Numeric `X.Y.Z` comparison through `ReleaseChannel` | `android.tag`, `android-vX.Y.Z`, uploaded `.apk` |
| Presentation | Version, notes, and release URL | Compose dialog with Markdown and images |

## Ownership and data flow

| Layer | Owner | Responsibility |
| --- | --- | --- |
| Shared | [CheckForAppUpdate](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/update/CheckForAppUpdate.kt) | Uses `AppReleaseSource` to obtain the tag and release, and `UpdateNoticeStore` to query and record versions. |
| Android | [MainActivity](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt) and [AppUpdateViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/AppUpdateViewModel.kt) | Start the check and expose pending state to Compose. |
| Android | [GitHubAppReleaseSource](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/GitHubAppReleaseSource.kt) and [UpdateNoticePreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/UpdateNoticePreferences.kt) | Read release metadata and record shown versions in Preferences DataStore. |
| Android | [AppUpdatePreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/AppUpdatePreferences.kt) | Persist the automatic update checks setting in Preferences DataStore. |

### Startup with a newer release

```mermaid
sequenceDiagram
    participant H as MainActivity
    participant M as AppUpdateViewModel
    participant U as CheckForAppUpdate
    participant R as AppReleaseSource
    participant S as UpdateNoticeStore
    H->>M: Start once in an eligible build
    M->>U: check(installedVersion)
    U->>R: Read latest Android tag
    U->>S: Check history for newer version
    U->>R: Fetch eligible tag's release
    U-->>M: Return update candidate
    M->>U: markShown(update)
    U->>S: Record version if absent
    S-->>U: Return whether version was added
    U-->>M: Return recorded status
    alt Version added
        M-->>H: Expose notice state
    else Version already recorded
        M-->>H: No notice
    end
```

## Shared contract

- The release manifest supplies the candidate for the Android channel. The use case accepts a matching `android-v` prefix and three numeric components. For example, Android compares `android-v1.10.0` as newer than installed `1.9.0`. [Release manifest](../../../releases/latest-release.json) · [Shared version tests](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/update/CheckForAppUpdateTest.kt) · [Build and release](../build-and-release/README.md)
- Only a newer, unseen version reaches the GitHub release lookup. The adapter requires the exact tag, a publication timestamp, and an uploaded APK. Drafts are ineligible, and published prereleases qualify. For example, a published `android-v1.0.1` with only `SHA256SUMS` yields no notice. [Android source](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/GitHubAppReleaseSource.kt)
- **Later** dismisses the notice. **Update** dismisses it and opens the GitHub release page for the exact tag, where the user can obtain the package manually. Empty notes have a localized fallback. [Android dialog](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/AppUpdateDialog.kt)

## Android

`MainActivity` starts the startup check for the `prod` flavor, including `prodDebug`, once the automatic update checks setting has loaded and when it is enabled (default on). The Settings screen also offers **Check for updates now**, which bypasses the once-per-version notice marker. `AppUpdateViewModel` retains the check and pending dialog through configuration changes, and Compose collects that state with the activity lifecycle. **Later**, Back, and outside taps dismiss the dialog. [MainActivity](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt) · [AppUpdatePreferences](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/AppUpdatePreferences.kt) · [GeneralContent](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/GeneralContent.kt) · [AppUpdateViewModel](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/AppUpdateViewModel.kt) · [AppUpdateDialog](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/AppUpdateDialog.kt)

Markwon renders scrollable notes, including tables, task lists, and Markdown or HTML images. Image loads are asynchronous and fit the available width. For example, a relative image path resolves to raw repository content at the release tag, while a relative link opens the tagged file on GitHub. Links and images require HTTP(S) destinations. The notes view releases its image-loading resources when removed. [ReleaseNotesMarkdown](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/ReleaseNotesMarkdown.kt) · [ReleaseNotesUrl](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/ReleaseNotesUrl.kt)

Release-note images are the reason `usesCleartextTraffic="true"` remains in the manifest: the image loader uses `HttpURLConnection` and accepts both `http` and `https` image URLs. Last.fm, MusicBrainz, artist artwork, update checks, and the bundled plugins use HTTPS only.

## Persistence and lifecycle

The host records the version before publishing pending UI state. Android stores the version set under `shown_versions` in the `update_notices` DataStore. The store returns whether the version was newly added. For example, dismissing a notice for `1.0.1` leaves that version recorded, so relaunching the same install skips it even if the app is still on `1.0.0`. [Android store](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/UpdateNoticePreferences.kt)

The startup check runs asynchronously. A failed lookup logs the error and leaves the app usable. For example, an offline launch before the release is recorded can check again in a new session. A successful history write consumes the notice even if the app closes before presentation. [Android model](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/update/AppUpdateViewModel.kt)

## Publishing

The app reads the repository's public manifest directly from `https://raw.githubusercontent.com/AMWolfstein/Sistrum/main/releases/latest-release.json`. After Android Release publishes a tag with an uploaded APK, its workflow advances the Android pointer in `releases/latest-release.json` on `main`. For example, uploading an APK without advancing the manifest leaves clients checking the previous tag. [Release manifest](../../../releases/latest-release.json) · [Android Release workflow](../../../.github/workflows/android-release.yml) · [Build and release](../build-and-release/README.md)

## Verification

Run focused checks from the repository root after the Android setup in [Build and release](../build-and-release/README.md):

```sh
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest --tests '*CheckForAppUpdateTest'
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest --tests 'com.amwolfstein.sistrum.update.*'
```

The shared suite covers version ordering, channel isolation, and failure and cancellation before recording. Android host tests cover the [release adapter](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/update/GitHubAppReleaseSourceTest.kt), [history](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/update/UpdateNoticePreferencesTest.kt), [ViewModel](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/update/AppUpdateViewModelTest.kt), and [URL handling](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/update/ReleaseNotesUrlTest.kt).

The Android instrumentation suites cover [dialog actions and scrolling](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/update/AppUpdateDialogTest.kt) and [Markdown links, images, and theme changes](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/update/ReleaseNotesMarkdownTest.kt). They ran on a connected Android 15 ARM64 phone for the M002 local verification pass. No live remote release discovery has been exercised because no `android-v1.0.0` tag or GitHub release has been published yet.
