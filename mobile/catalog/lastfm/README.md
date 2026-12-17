# Last.fm

Android connects to Last.fm from Settings → Integration → Last.fm. The app owns its account session and sends playback activity directly to Last.fm. Shared logic decides when a playback attempt is eligible for Now Playing and a scrobble. [Shared tracker](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmScrobbleTracker.kt)

## Platform status

| Capability | Shared | Android |
| --- | --- | --- |
| Browser authorization | Callback route used by the client | Intent routed by `MainActivity` |
| Now Playing and scrobble | Position thresholds and one event of each kind per attempt | Direct HTTPS submissions |
| Love and unlove | Platform-owned | Player's Favorites toggle |
| Account storage | Platform-owned | Keystore-encrypted session key in DataStore |

## Ownership and data flow

| Component | Responsibility |
| --- | --- |
| Shared `LastFmScrobbleTracker` | Tracks the active library track ID and emits playback events. [Tracker](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmScrobbleTracker.kt) |
| Android `LastFmService` | One process-scoped instance shared by the activity and playback service. Owns authorization, session persistence, profile image cache, signed requests, and playback event dispatch. [Service](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmService.kt) · [Activity](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt) · [Playback service](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt) |

### Connect an account

```mermaid
sequenceDiagram
    actor Listener
    participant App as Sistrum
    participant Browser as Last.fm in browser
    participant API as Last.fm API
    participant Store as Session store
    Listener->>App: Tap Connect
    App->>Browser: Open authorization URL with cb=sistrum://auth
    Browser->>App: Return to sistrum://auth with token
    App->>API: Exchange token with auth.getSession
    API-->>App: Return username and session key
    App->>Store: Save encrypted account
    App-->>Listener: Display connected username
```

Connect requires both build credentials. For example, a build with an API key and an empty API secret disables Connect. With both values, accepting access in the browser returns a token to the app. The service exchanges it for a valid username and session key and persists them before reporting success. A failed exchange surfaces an error in Settings. API requests use HTTPS and a Last.fm MD5 signature over sorted request fields plus the API secret. [Credential setup](../build-and-release/README.md#optional-lastfm-credentials) · [Settings](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/ui/screens/IntegrationContent.kt) · [HTTP API](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmHttpApi.kt)

## Shared contract

The tracker emits Now Playing once at a reported position of at least three seconds. It emits a scrobble once when a track longer than 30 seconds reaches half its duration or four minutes, whichever comes first. A 200-second track reaches those thresholds at 3 and 100 seconds. A 10-minute track scrobbles at four minutes. A 20-second track can emit Now Playing, with no scrobble. The tracker ignores updates for paused playback or a different track ID. [Event rules](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmScrobbleTracker.kt) · [Qualification rule](../../sharedLogic/src/main/kotlin/com/amwolfstein/sistrum/player/ListeningTracker.kt)

Starting a new playback attempt resets both flags, even for an automatic repeat of the same track or an incoming track at a gapless or crossfade handoff. Pausing and resuming an active attempt preserves its flags. Seeking adjusts the scrobble timestamp to the current Unix time in whole seconds minus the target position in whole seconds. For example, seeking to 90 seconds at Unix time 1,700,000,000 sets the timestamp to 1,699,999,910. A subsequent playing update can qualify immediately if it crosses a threshold, while an event already emitted for that attempt stays consumed. [PlaybackService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/player/PlaybackService.kt) · [LastFmService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmService.kt)

## Behavior

Playback submissions require a connected session and a title and artist. They can include album, album artist, positive track number, and duration in whole seconds when available. For example, an album labeled `Unknown Album` is omitted, and 200,000 milliseconds is sent as a duration of 200 seconds. Only a scrobble carries the playback start timestamp. The tracker consumes eligibility before the network result. If a scrobble fails while offline, the app can still save local listening history and the same attempt has no Last.fm retry. [LastFmService](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmService.kt) · [LastFm catalog](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmCatalog.kt) · [Local listening](../listening/README.md)

## Android

- The activity accepts the `sistrum://auth` callback (and the legacy `sistrum://lastfm/auth` route) with a nonblank token from an initial or subsequent intent. It consumes the intent data and forwards the URI to the service, which waits for session restore before exchange. For example, a matching callback with an empty token is ignored by the activity. The exchange uses GET. [Manifest](../../androidApp/src/main/AndroidManifest.xml) · [Intent routing](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/MainActivity.kt) · [HTTP API](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmHttpApi.kt)
- Playback reporting resolves metadata from the local library through `LastFmCatalog`. It sends the first credited artist, so if structured metadata lists `Earth, Wind & Fire` and `Guest Artist`, both playback reporting and love requests use `Earth, Wind & Fire` intact. The player's individual Favorites toggle first writes the local change and then sends `track.love` or `track.unlove` for the library ID. Bulk Add to Favorites writes local membership only. A remote failure leaves the local change in place. [Playback metadata](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmCatalog.kt) · [Love and unlove](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmService.kt)

## Persistence and lifecycle

- DataStore holds the username, the AES-GCM-encrypted session key, and the relative avatar path. Android Keystore holds the encryption key. For example, a relaunch can restore the username and show an existing cached avatar while refreshing the profile. Avatar downloads require HTTPS, image data, and a size of at most 2 MiB. Disconnect removes the stored account and avatar reference before clearing the in-memory session and attempts to delete the avatar file. [Session store](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmSessionStore.kt) · [Service lifecycle](../../androidApp/src/main/kotlin/com/amwolfstein/sistrum/lastfm/LastFmService.kt)

## Verification

Run focused suites from the repository root using the [mobile build setup](../build-and-release/README.md).

```sh
./mobile/gradlew -p mobile :sharedLogic:testAndroidHostTest \
  --tests 'com.amwolfstein.sistrum.lastfm.LastFmScrobbleTrackerTest'
./mobile/gradlew -p mobile :androidApp:testDevDebugUnitTest \
  --tests 'com.amwolfstein.sistrum.lastfm.LastFmServiceTest' \
  --tests 'com.amwolfstein.sistrum.parity.integrations.LastFmParityTest'
```

- Shared tests cover threshold boundaries and per-attempt events. Android host tests cover signature generation, callback route validation, avatar selection, and catalog resolution. Android Compose tests cover the Settings presentation and ran on a connected Android 15 ARM64 phone for the M002 local verification pass. [Tracker tests](../../sharedLogic/src/test/kotlin/com/amwolfstein/sistrum/lastfm/LastFmScrobbleTrackerTest.kt) · [Android host tests](../../androidApp/src/test/kotlin/com/amwolfstein/sistrum/lastfm/LastFmServiceTest.kt) · [Compose tests](../../androidApp/src/androidTest/kotlin/com/amwolfstein/sistrum/ui/screens/IntegrationContentTest.kt)
- For live verification, connect a Last.fm test account in a configured build, relaunch to check session restore, then play a known track through both thresholds. Confirm the activity on Last.fm, toggle a player favorite to verify love and unlove, then disconnect and confirm that relaunch shows Connect. Live Last.fm verification was not performed for the M002 local verification pass.
