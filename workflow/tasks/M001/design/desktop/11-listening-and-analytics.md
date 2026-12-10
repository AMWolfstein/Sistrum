# Listening history and analytics (`D-LST`)

Sources: `Airmedy/Domain/Listening/*`, `Airmedy/Application/Listening/ListeningRecorder.swift`,
`Airmedy/Application/Analytics/AnalyticsService.swift`,
`Airmedy/Infrastructure/SQLite/{SQLiteListening,SQLiteAnalytics}.swift`,
`catalog/analytics`. Tests: `ListeningTests`, `HomeAnalyticsTests`, `HomeOverviewTests`.

## Sessions and attempts

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LST-01 | A listening session accrues active time only while playing; pauses are excluded. Minimum recorded session is **10 s**; checkpoints are written every **60 s**. | `Domain/Listening/Listening.swift` | MUST. |
| D-LST-02 | A playback attempt starts when a track starts (including from a seek) and ends as completed, skipped, stopped, or failed. | `ListeningRecorder`, `PlaybackAttempt` | MUST. |
| D-LST-03 | Play count increments on a *completed* attempt, not on load or on a skip. | `ListeningTests`; `PlaybackService` | MUST. |
| D-LST-04 | Session time is split at local midnight so daily aggregates never mix days. | `Listening.swift` (midnight split) | MUST. |
| D-LST-05 | Open attempts are recovered on startup (closed or resumed once) so a crash does not leave an infinite attempt. | `ListeningRecorder.recoverOpenAttempts` | MUST. |
| D-LST-06 | Crossfade start finalizes the outgoing attempt and starts the incoming one at the fade boundary. | `PlaybackService.record(listening.crossfadeStarted…)` | MUST. |
| D-LST-07 | Seeking forward past the end of a track does not count as a completed play; only natural/gapless completion does. | `ListeningTests`, `PlaybackService` | MUST. |
| D-LST-08 | Waiting/stopped states do not accrue session seconds. | `Listening.swift` | MUST. |

## Aggregates

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LST-09 | Listening rows are keyed by `(track, source device, local date)` with seconds and play count; desktop and mobile sources are stored separately and summed for totals. | `SQLiteListening`; `HomeAnalyticsTests.testListeningSeparatesDevicesRangesAndFinalizedAttempts` | MUST. Do not merge sources at write time. |
| D-LST-10 | Analytics ranges are computed from local dates; the test fixture uses 2025-03-12 as "today" and distinguishes current vs previous windows. | `AnalyticsService`, `HomeAnalyticsTests` | MUST. |
| D-LST-11 | Home analytics exposes totals (tracks, albums, artists, playlists, bytes), growth points, quality distribution, top genres/artists/tracks, outcomes, average session, and streak. | `Domain/Listening/Analytics.swift` | MUST for the home dashboard contract. |
| D-LST-12 | Streak counts consecutive local days with listening activity, ending today or yesterday; a gap breaks it. | `AnalyticsService`; `HomeAnalyticsTests` | MUST. |
| D-LST-13 | Percent change is nil when the previous window is zero (not infinity/0). | `Analytics.swift` (`change: Double?`) | MUST. |
| D-LST-14 | Top lists are bounded and ordered by seconds then plays, with a stable tie-break. | `AnalyticsService` | SHOULD. |
| D-LST-15 | Daily attempt stats are per source device and local date: `attempts, completed, skipped, stopped, listened_seconds`. | `daily_playback_attempt_stats`; `HomeAnalyticsTests` | MUST. |
| D-LST-16 | Attempt validation rejects impossible days. Exact message shape: `daily_attempt[0] 2027-01-15: more ended than attempts 1, completed 1, skipped 1, stopped 0, listened_seconds 3` (completed+skipped+stopped must not exceed attempts). | `MobileSyncProtocol` validation; `MobileSyncTests` | MUST. Same text is used in sync validation errors. |
| D-LST-17 | Analytics queries read only local tables; nothing is sent anywhere. | `AnalyticsService` | MUST. |
| D-LST-18 | Deleting a track removes or detaches its listening rows according to the FK policy, without corrupting aggregates. | `SQLiteListening` schema | MUST. Choose and document one policy; desktop uses FK cascade where declared. |

## Scrobbling

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-LST-19 | Last.fm now-playing is sent once per track at position **3.0 s**, only while playing and authenticated. | `Domain/LastFm/LastFm.swift` (`nowPlayingPosition`) | MUST. |
| D-LST-20 | Scrobble requires duration > **30 s** and either half the duration played or **240 s** played, whichever comes first. | `minimumScrobbleDuration`, `scrobbleCapPosition` | MUST. |
| D-LST-21 | A track skipped before the threshold is never scrobbled; a repeat play creates a new scrobble. | `LastFmService`; `LastFmTests` | MUST. |
| D-LST-22 | Submissions use an in-memory FIFO of 64 (`bufferingOldest`: new items are dropped when full). Events before the session loads wait; they are dropped while disconnected; missing or untagged tracks are skipped; failures are only reported. There is no durable retry. | `LastFmService.submissionQueueSize`, `submit`; `LastFmTests.testPlaybackAndFavoriteEventsSubmitInOrderThroughCatalog` | MUST. |
| D-LST-23 | Last.fm failure never blocks playback or listening-history writes. | `LastFmService` | MUST. |
| D-LST-24 | An explicit favorite change sends Last.fm love (on) or unlove (off), through the same queue. | `LastFmService.favoriteChanged`; same test | MUST. |
