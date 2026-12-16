# App updates

Airmedy checks for a newer published Android release at startup and shows its version and GitHub release notes once per version. The shared use case decides eligibility, while Android owns HTTP, notice history, and presentation. [CheckForAppUpdate](../../sharedLogic/src/commonMain/kotlin/me/misa198/airmedy/update/CheckForAppUpdate.kt)

## Platform status

| Contract | Shared | Android |
| --- | --- | --- |
| Startup gate | The host starts the check | `prod` flavor, using `BuildConfig.VERSION_NAME` |
| Release channel | Numeric `X.Y.Z` comparison through `ReleaseChannel` | `android.tag`, `android-vX.Y.Z`, uploaded `.apk` |
| Presentation | Version, notes, and release URL | Compose dialog with Markdown and images |

## Ownership and data flow

| Layer | Owner | Responsibility |
| --- | --- | --- |
| Shared | [CheckForAppUpdate](../../sharedLogic/src/commonMain/kotlin/me/misa198/airmedy/update/CheckForAppUpdate.kt) | Uses `AppReleaseSource` to obtain the tag and release, and `UpdateNoticeStore` to query and record versions. |
| Android | [MainActivity](../../androidApp/src/main/kotlin/me/misa198/airmedy/MainActivity.kt) and [AppUpdateViewModel](../../androidApp/src/main/kotlin/me/misa198/airmedy/update/AppUpdateViewModel.kt) | Start the check and expose pending state to Compose. |
| Android | [GitHubAppReleaseSource](../../androidApp/src/main/kotlin/me/misa198/airmedy/update/GitHubAppReleaseSource.kt) and [UpdateNoticePreferences](../../androidApp/src/main/kotlin/me/misa198/airmedy/update/UpdateNoticePreferences.kt) | Read release metadata and record shown versions in Preferences DataStore. |
| Android | [AppUpdatePreferences](../../androidApp/src/main/kotlin/me/misa198/airmedy/update/AppUpdatePreferences.kt) | Persist the automatic update checks setting in Preferences DataStore. |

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
    U->>R: Read platform tag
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

- The release manifest supplies the candidate for the Android channel. The use case accepts a matching prefix and three numeric components. For example, Android compares `android-v1.10.0` as newer than installed `1.9.0`. Android 1.x clients expect the legacy `mobile-v` prefix. [Release manifest](../../../releases/latest-release.json) · [Shared version tests](../../sharedLogic/src/commonTest/kotlin/me/misa198/airmedy/update/CheckForAppUpdateTest.kt) · [Build and release](../build-and-release/README.md)
- Only a newer, unseen version reaches the GitHub release lookup. The adapter requires the exact tag, a publication timestamp, and an uploaded APK. Drafts are ineligible, and published prereleases qualify. For example, a published `android-v1.0.1` with only `SHA256SUMS` yields no notice. [Android source](../../androidApp/src/main/kotlin/me/misa198/airmedy/update/GitHubAppReleaseSource.kt)
- **Later** dismisses the notice. **Update** dismisses it and opens the GitHub release page for the exact tag, where the user can obtain the package. Empty notes have a localized fallback. [Android dialog](../../androidApp/src/main/kotlin/me/misa198/airmedy/update/AppUpdateDialog.kt)

## Android

`MainActivity` starts the startup check for the `prod` flavor, including `prodDebug`, once the automatic update checks setting has loaded and when it is enabled (default on). The Settings screen also offers **Check for updates now**, which bypasses the once-per-version notice marker. `AppUpdateViewModel` retains the check and pending dialog through configuration changes, and Compose collects that state with the activity lifecycle. **Later**, Back, and outside taps dismiss the dialog. [MainActivity](../../androidApp/src/main/kotlin/me/misa198/airmedy/MainActivity.kt) · [AppUpdatePreferences](../../androidApp/src/main/kotlin/me/misa198/airmedy/update/AppUpdatePreferences.kt) · [App](../../androidApp/src/main/kotlin/me/misa198/airmedy/App.kt) · [AppUpdateViewModel](../../androidApp/src/main/kotlin/me/misa198/airmedy/update/AppUpdateViewModel.kt) · [AppUpdateDialog](../../androidApp/src/main/kotlin/me/misa198/airmedy/update/AppUpdateDialog.kt)

Markwon renders scrollable notes, including tables, task lists, and Markdown or HTML images. Image loads are asynchronous and fit the available width. For example, a relative image path resolves to raw repository content at the release tag, while a relative link opens the tagged file on GitHub. Links and images require HTTP(S) destinations. The notes view releases its image-loading resources when removed. [ReleaseNotesMarkdown](../../androidApp/src/main/kotlin/me/misa198/airmedy/update/ReleaseNotesMarkdown.kt) · [ReleaseNotesUrl](../../androidApp/src/main/kotlin/me/misa198/airmedy/update/ReleaseNotesUrl.kt)

## Persistence and lifecycle

The host records the version before publishing pending UI state. Android stores the version set under `shown_versions` in the `update_notices` DataStore. The store returns whether the version was newly added. For example, dismissing a notice for `2.0.1` leaves that version recorded, so relaunching the same install skips it even if the app is still on `2.0.0`. [Android store](../../androidApp/src/main/kotlin/me/misa198/airmedy/update/UpdateNoticePreferences.kt)

The startup check runs asynchronously. A failed lookup logs the error and leaves the app usable. For example, an offline launch before the release is recorded can check again in a new session. A successful history write consumes the notice even if the app closes before presentation. [Android model](../../androidApp/src/main/kotlin/me/misa198/airmedy/update/AppUpdateViewModel.kt)

## Publishing

The app reads the repository's public manifest directly. After the matching package is published, **Bump Landing Download Version** advances the Android pointer when run with `mobile` enabled. For example, uploading an APK alone leaves clients checking the previous Android tag until the pointer advances. [Release manifest](../../../releases/latest-release.json) · [Build and release](../build-and-release/README.md)

## Verification

Run the focused checks from the repository root after the Android setup in [Build and release](../build-and-release/README.md).

```sh
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest --tests '*CheckForAppUpdateTest'
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest --tests 'me.misa198.airmedy.update.*'
```

The shared suite covers version ordering, channel isolation, and failure and cancellation before recording. Android host tests cover the [release adapter](../../androidApp/src/test/kotlin/me/misa198/airmedy/update/GitHubAppReleaseSourceTest.kt), [history](../../androidApp/src/test/kotlin/me/misa198/airmedy/update/UpdateNoticePreferencesTest.kt), [ViewModel](../../androidApp/src/test/kotlin/me/misa198/airmedy/update/AppUpdateViewModelTest.kt), and [URL handling](../../androidApp/src/test/kotlin/me/misa198/airmedy/update/ReleaseNotesUrlTest.kt).

The Android instrumentation suites cover [dialog actions and scrolling](../../androidApp/src/androidTest/kotlin/me/misa198/airmedy/update/AppUpdateDialogTest.kt) and [Markdown links, images, and theme changes](../../androidApp/src/androidTest/kotlin/me/misa198/airmedy/update/ReleaseNotesMarkdownTest.kt). With device testing authorized, an older eligible install and a newer published tag exercise live discovery. Select **Later** and relaunch to check history. With fresh test app data, select **Update** to check the external release URL.
