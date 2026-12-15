# M001 Android differences: SAF library roots (T005)

`REFERENCE.md` approves SAF tree grants as the Android form of desktop
security-scoped bookmarks and requires the canonical path for identity. These
are the concrete consequences of that approved platform form.

## Roots and identity

| Desktop | Android |
| --- | --- |
| Security-scoped bookmark to a folder URL | Persisted `content://.../tree/...` grant from the system folder picker |
| Path is the resolved filesystem path | Path is derived from the `com.android.externalstorage.documents` tree document ID (`primary:` or a volume UUID) |
| Bookmark can go stale and be refreshed | SAF grants do not go stale; the app checks the persisted grant on every access |
| Any folder the user can open | Only roots whose document ID has a stable external-storage path. Cloud/synthetic providers are refused as unavailable rather than given invented identities |

The path format is `/storage/emulated/0/<relative>` for `primary:` and
`/storage/<volume-uuid>/<relative>` for other external volumes. Trailing
slashes are removed. A moved or renamed file gets a new path-derived ID, exactly
like the pinned desktop; a folder that is merely unavailable keeps its tracks.

## Reading files without direct path access

Scoped storage does not allow opening `/storage/...` paths directly. The
scanner opens the selected document through `ContentResolver` and passes the
open descriptor to the native tag reader as `/proc/self/fd/N`. The descriptor
name has no extension, so the JNI bridge passes the pinned extension's TagLib
type explicitly; content detection alone misses DSDIFF. No audio file is copied
and no broad storage permission is requested. Every golden fixture is covered
through an extensionless descriptor path on the host; the real provider and
`/proc/self/fd` behavior is covered by the T022 run.

## Walk rules

- Audio extensions are exactly the desktop set; matching is case-insensitive.
- Hidden files (leading dot) are skipped. Hidden directories are still
  traversed, matching `FileManager.enumerator`, whose name check only skips
  non-directories.
- The stock external-storage provider was not observed to publish symlink
  documents, and Android SAF has no document flag equivalent to
  `isSymbolicLink`. The walker skips an entry when a provider marks it as a
  symlink (proven with a real filesystem symlink on the host), but a third-party
  SAF provider that exposes symlinks as ordinary documents cannot be identified
  or exercised without a device run. This is not a verified guarantee that SAF
  never exposes symlinks.
- A root that cannot be listed is `unavailableFolder`. A subdirectory or audio
  stamp that cannot be read after a readable root makes the whole folder result
  partial, so it is discarded and **no tracks are deleted**.
- Missing `SIZE` or `LAST_MODIFIED` on an audio document is a partial scan, not
  a zero-byte file. This prevents a provider quirk from deleting a library.

## Revocation and relinking

A revoked grant fails the persisted-permission check before listing. The
service records the failure, leaves the folder and every track in place, and
does not advance the metadata schema version. Re-selecting the same tree with
`restoreAccess` keeps the folder id, path-derived track ids, play counts and
favorites. Selecting a different path is refused; there is no silent remap.

## Background scheduling

While the app process is alive the in-process scheduler keeps desktop timing
(including the domain-only `15s` interval). Every timer pass asks the same
foreground owner as a manual scan, so a long rescan shows progress and Cancel.
Android 12+ can refuse a foreground-service start from the background. The
timer then falls back to a one-time WorkManager scan, whose worker also shows
progress and Cancel; WorkManager owns the background-start exemption and may
delay the run. This is the approved fallback for the `REFERENCE.md` foreground
rule. WorkManager also provides the periodic form: work for `15m`, `30m` and
`1h`, and no periodic work for `launch` or `manual`; `launch` is the in-process
startup pass, so no second worker is queued for it. WorkManager cannot repeat
faster than 15 minutes, so `15s` stays timer-only. A worker wake replaces the
in-process startup pass, and the next in-process interval starts one full period
after the worker scan finishes, like the pinned Swift loop. The worker
notification shows the same progress and Cancel as the foreground service.
Cancel stops only the current worker-owned run through a per-run broadcast; the
recurring WorkRequest stays enqueued.

## Visible progress

Long scans run in a `dataSync` foreground service with a progress notification
and a cancel action, as required by the reference. That includes the first add,
a relink, a manual sync and a timer pass. Cancelling never deletes existing
tracks and never commits a folder deletion that had not already committed. A
Cancel that arrives before a reserved request is consumed releases Busy, and a
cancel between starting the scan job and its first instruction is handled by a
completion hook rather than leaving the scanner Busy forever.

## Database/native consequences

- Artwork cleanup can only include tables that exist. Playlist artwork joins
  the active-key union when T011 creates the playlist tables.
- Search index maintenance is T013; the scanner persists tracks and
  relationships now.
- Analysis rows are T010; the scanner updates the file stamp so T010 can apply
  the desktop reset rule when those tables exist.

# Home and Library keep the original Android design (user decision, during M001-T022)

The user asked for the Home and Library views of the original Android app, fed by
the files on the phone, instead of copies of the desktop views. The user also
asked to remove Recently Added from the Library and restore the original plain
playlist browser and album track rows.

- **U-HOME-05 (user-approved difference, row stays Verified):** there is no Recently Added section, page or empty
  placeholder. New files are listed in Tracks like every other track. Baseline
  test names are kept because the gate pins them; their comments state they now
  check the original Android Library root.
- **U-SHELL-03 (user-approved difference, row stays Verified):** Android has no sidebar, and the Library > Playlists
  browser was restored to its original plain list without pinned drag reorder or
  drag handles. Baseline test names are kept with comments stating what they now
  check.
- **U-LIB-11 (user-approved difference, row stays Verified):** the desktop track table and its column options
  (sortable headers, drag/move, resize, hide/show, Compact Mode and third-click
  sort clear) are removed from the Android views. Tracks keeps its simple row
  list with the toolbar sort menu and filter; album details keeps the album's
  own row order and plain rows. Baseline test names are kept with comments
  stating what they now check.
- **G-22 (user-approved difference, row stays Verified):** desktop track table parity (all columns, widths, compact
  rows and actions) is removed together with U-LIB-11. The `TrackTableOptions`
  model and preference decoding remain tested on the host but are not shown in
  the Android UI.
- **U-LIB-02 (Verified, partly remains):** the album options menu still offers
  list/grid layout, sorting and the sort-order toggle. The desktop column
  toggles and Compact Mode toggle are removed. Evidence cites the remaining
  layout/sort tests.
- **D-23 (Verified, partly remains):** the Pinned section and pinned drag
  reorder are removed. The playlist menu still pins and unpins playlists,
  Favorites still comes first, and the browser renders no drag handles.
  Evidence cites the remaining device test and its doc comment says what it
  checks.
