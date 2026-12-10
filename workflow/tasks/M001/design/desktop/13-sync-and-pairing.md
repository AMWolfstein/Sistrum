# Sync, pairing and remote control (`D-SYN`)

Sources: `Airmedy/Domain/MobileSync/*`, `Airmedy/Application/MobileSync/*`
(MobileLibrarySyncService 703, MobileSyncProtocol, PairingProtocol, PairingService 475,
SyncJSON), `Airmedy/Infrastructure/MobileSync/*` (MQTTSyncBroker 470,
NWSyncHTTPServer, LocalNetwork, CryptoKitSyncCrypto, File/KeychainPairingKeyStore,
NativeMobileSyncFiles), `catalog/mobile-sync`. Tests: `MobileSyncTests` (1,242 lines).

This is the only network surface besides lyrics/artwork plugins, MusicBrainz and
Last.fm. It is desktop-to-phone on the LAN, not cloud sync.

## Protocol identity

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-SYN-01 | Library sync protocol version is **1**; the desktop accepts only version 1 from a mobile. | `MobileSyncProtocol.version`, `supportedVersions` | MUST. |
| D-SYN-02 | Pairing protocol version is **2**; v1 peers cannot pair with v2 peers. | `PairingProtocol.version` | MUST. |
| D-SYN-03 | MQTT topics are `airmedy/library-sync/v1/<desktop>/<mobile>/request`, `…/aborted`, receipt filter `…/<desktop>/+/receipt`; playlist reconciliation uses `airmedy/playlist-sync/v1/...` with `/result`; pairing uses `airmedy/pairing/v2/<desktop>/request` and `…/response/<mobile>`. | `MobileSyncProtocol`, `PairingProtocol` | MUST. Exact strings are the wire contract. |
| D-SYN-04 | Sync JSON is compact, field-ordered and signed over the re-encoded fields with an empty `signature`. Verifiers must re-encode identically. | `MobileSyncProtocol`, `SyncJSON`; `MobileSyncTests.testSignedJSONMatchesMobileEncoding` | MUST. Asserted literal: `{"version":1,"reconciliation_id":"r","sessions":[],"attempts":[],"daily_tracks":[],"daily_attempts":[],"signature":""}`. |
| D-SYN-05 | Signatures are Ed25519 (Curve25519 signing) with raw 32-byte public keys and 64-byte signatures; hashing is SHA-256. | `CryptoKitSyncCrypto.swift` | MUST. Android: Ed25519 with the same raw key encoding. |
| D-SYN-06 | Base64URL without padding is used for keys, nonces and tokens. | `PairingProtocol`, `Base64URL` | MUST. |

## Payload limits

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-SYN-07 | Manifest bodies: **32 MiB** total (`32 << 20`); mutation batch: **512 KiB**; artwork: **10 MiB**. | `MobileSyncProtocol` | MUST. |
| D-SYN-08 | Pairing payload: **16 KiB** maximum; oversized requests are rejected before parsing. | `PairingProtocol.maxPayload` | MUST. |
| D-SYN-09 | Pairing pending requests expire after **2 minutes**; resolved request IDs are remembered for **10 minutes** to reject replays. | `PairingService` | MUST. |
| D-SYN-10 | Sync rejects timestamps outside a **5-minute** clock window; reconciliation has a **30 s** timeout; nonces live **300 s**. | `MobileSyncService`, `MobileSyncProtocol` | MUST. |
| D-SYN-11 | Manifest hashing uses **4** digest workers; manifest order is deterministic so the hash is stable. | `MobileSyncService` | MUST. |
| D-SYN-12 | Local HTTP server limits: 16 KiB headers, 32 MiB + 1 body, 10 s header timeout, 256 KiB write chunks. | `NWSyncHTTPServer.swift` | MUST. Reimplement with the same caps. |
| D-SYN-13 | Manifest and reconciliation URLs are plain `http://<lan-host>:<port>/mobile-sync/v1/...`; TLS is not used on the LAN. Integrity/authenticity comes from signatures. | `MobileLibrarySyncService` | MUST. Do not add a trust requirement the desktop does not have; do not drop signatures. |

## Pairing

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-SYN-14 | Pairing is request/response over MQTT plus a QR/URI `airmedy://pair/v2?host=…&port=…&desktop_id=…&desktop_name=…&public_key=…` with `+` percent-encoded as `%2B`. | `PairingProtocol.discoveryURI` | MUST. |
| D-SYN-15 | Discovery advertises `_airmedy-pair._tcp` with TXT version 2 and a token `base64url(SHA-256("airmedy-discovery-v1" ‖ desktopPublicKey)[0..<16])`; the UUID is never advertised. | `PairingProtocol.discoveryToken`, `LocalNetwork` | MUST. |
| D-SYN-16 | Request signing input is a domain-separated binary stream: context `airmedy.mobile-pairing.request.v2`, version byte, type, request ID, desktop ID, desktop key bytes, mobile ID, mobile name, mobile platform, mobile key bytes, nonce bytes, issued-at int64. | `PairingProtocol.requestSigningInput` | MUST. Byte-for-byte; JSON is never signed directly. |
| D-SYN-17 | Response signing input uses context `airmedy.mobile-pairing.response.v2` and includes request ID, decision, desktop ID, desktop key, mobile ID, mobile key, request nonce, desktop nonce, issued-at. | `PairingProtocol.responseSigningInput` | MUST. |
| D-SYN-18 | The desktop generates its own 32-byte nonce for the response; the mobile nonce is echoed. A missing/short nonce rejects the message. | `PairingProtocol` | MUST. |
| D-SYN-19 | Pairing decisions are persisted only after a valid signature; rejected requests do not create a trusted peer. | `PairingService` | MUST. |
| D-SYN-20 | Pairing keys are stored in the Keychain on macOS (service `<bundle>.pairing`); Android must use Keystore-backed storage. | `File/KeychainPairingKeyStore` | SHOULD (storage may differ, secrecy may not). |
| D-SYN-21 | Re-pairing an existing mobile ID replaces the stored key only after the new request verifies; a failed re-pair leaves the old key usable. | `PairingService` | MUST. |

## Library sync

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-SYN-22 | Sync scope is `all` or an explicit selection of track IDs; the plan contains only in-scope assets and never the whole DB. | `MobileSyncScope`, `MobileLibrarySyncService` | MUST. |
| D-SYN-23 | The desktop prepares a manifest of asset metadata (ID, size, path/hash) and serves it over the local HTTP server; the mobile downloads by asset ID. | `MobileLibrarySyncService`, `NWSyncHTTPServer` | MUST. |
| D-SYN-24 | Assets are content-addressed; a mobile receipt with a complete flag acknowledges one asset, and an incomplete receipt carries an error code. | `MobileSyncProtocol.Receipt` | MUST. |
| D-SYN-25 | `insufficient_storage` receipts require empty `asset_id`, `complete=false`, and non-negative `required_bytes`/`available_bytes`; any other shape is rejected. | `MobileSyncProtocol.decodeReceipt` | MUST. |
| D-SYN-26 | Duplicate/replayed receipts are idempotent: a second complete receipt for the same asset does not duplicate state. | `MobileLibrarySyncService` | MUST. |
| D-SYN-27 | A plan can be aborted (`failed` or `cancelled`); the mobile learns via the abort topic and does not wait forever. | `MobileSyncProtocol.syncAborted` | MUST. |
| D-SYN-28 | Sync never deletes desktop library files and never mutates desktop playlists; it is a read/export path. | `MobileLibrarySyncService` | MUST. |
| D-SYN-29 | Sync is paused/suspended when the app has no LAN route; it resumes when an address becomes available. | `LocalNetwork`, `PairingService` | SHOULD. |

## Playlist reconciliation

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-SYN-30 | Reconciliation request carries scope, batch URL, artwork URL and listening URL; all are under `/mobile-sync/v1/reconciliations/<id>`. | `MobileSyncProtocol.reconciliationRequest` | MUST. |
| D-SYN-31 | The mobile posts a mutation batch (≤ 512 KiB); the desktop responds with per-mutation `(mutation_id, status)` results in request order. | `ReconciliationResult` | MUST. |
| D-SYN-32 | Mutations are applied idempotently by mutation ID; a retry of an applied mutation returns its prior status. | `MobileLibrarySyncService` | MUST. |
| D-SYN-33 | Reconciliation timeout is 30 s; on timeout the desktop keeps accepted mutations and reports the rest as not applied. | `MobileLibrarySyncService` | MUST. |
| D-SYN-34 | Listening upload (sessions, attempts, daily tracks, daily attempts) is validated before write; invalid daily rows are rejected with the message in `D-LST-16`. | `MobileSyncProtocol.listeningJSON`; `MobileSyncTests` | MUST. |

## Remote control

| ID | Behavior/contract | Evidence | Parity note |
| --- | --- | --- | --- |
| D-SYN-35 | macOS media keys and Now Playing are local remote controls; they call the same playback service and never bypass queue rules. | `MacMediaControls`, `MacTrackNotifier` | SHOULD (Android MediaSession). |
| D-SYN-36 | There is no cloud remote-control API, account, or telemetry endpoint in the desktop app. | repository-wide search; `catalog/mobile-sync` | MUST for offline-first. |

## Network dependencies inventory

| Destination | Purpose | Required for | Failure behavior |
| --- | --- | --- | --- |
| LAN MQTT broker (embedded) | pairing + sync signaling | pairing/sync only | sync unavailable, app fully usable |
| `http://<lan>:<port>` (embedded server) | manifests, mutations, artwork | sync only | sync aborts |
| `lrclib.net` | lyrics provider | optional plugin | provider error, next provider |
| `lrc.red` | lyrics provider | optional plugin | provider error, next provider |
| `www.wikidata.org`, `commons.wikimedia.org` (+`upload.`/`thumb.wikimedia.org` for images) | artist artwork | optional plugin | no artwork, cached/fallback |
| MusicBrainz API | metadata matching / MBIDs | optional matching | cache miss → no match |
| Last.fm API | scrobbling | optional, authenticated | queued offline, playback unaffected |
| Wikipedia/Commons image hosts | artist artwork bytes | optional plugin | no artwork |

All network features are optional and must degrade without blocking local playback,
library import, search or analytics.
