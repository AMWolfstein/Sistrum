# M001 T008 playback follow-ups

T002 keeps `PlaybackQueue` in `QueueRulesMode.Android573ae10` by default so the
existing Android service, persistence and UI behave exactly as at `573ae10`. The
T002 parity tests use `QueueRulesMode.Desktop`, which follows
`Airmedy/Domain/Playback/PlaybackQueue.swift`.

T008 must switch the service to the desktop mode and close these cases together.
Do not delete the mode or change only the service half.

## Desktop queue rules turned on with the mode

- Past-end cursor on repeat-off end, remove current last, and prune last.
- Swift restore: filter the whole active order, validate shuffle, leave a
  missing or ordinary unselected ID at `-1`, and preserve the explicit
  past-end marker separately.
- Reorder updates `original` when shuffle is off.
- Shuffle with no selection leaves `-1` instead of selecting the first item.
- Append ignores already queued IDs instead of moving them to the tail.
- Play Next uses the Swift insertion point, source-order insert, incoming
  capacity, and trim rules, including inserting at the front when there is no
  selection.
- Play uses source start fallback `0` instead of clamping to the capped tail.
- Shuffle samples after the max-size cut (first 1,000) instead of shuffling the
  whole input first.
- `setMaxSize` becomes active; the default mode ignores it to stay at 1,000.
- Zero-capacity play/playShuffled produce an empty queue.

## Required cases

- **Switch the service to desktop mode.** Construct the live queue with
  `QueueRulesMode.Desktop` and delete the transitional mode/flag only after
  transport and persistence use the same cursor rules. Pass the same mode to
  `encodePlaybackSession` so new saved sessions write lowercase repeat values;
  the reader accepts both spellings throughout. Default-mode tests must then
  either move to desktop expectations or be retired with their behavior.
- **Natural completion followed by Play replays the last track.**
  `PlaybackService.swift:1042-1046` reselects the finished track before stopping;
  `play()` then loads that selected track. The current Android restart-from-first
  behavior is pre-existing T002 scope-excluded behavior.
- **Manual Next then Play, including Next on an already exhausted queue.**
  `PlaybackService.swift:603-610` reselects the prior track when `advance()`
  returns nil. Cover both a selected final track and a cursor already past the
  end with the final track retained for display.
- **Restore then Append or Play Next then Play loads the selected track, not the
  old decoder.** A restored decoder may still hold the previously stopped item
  while append/playNext changes the queue selection. Play must compare the
  decoder's track ID with the selected ID, including the no-selection case, and
  open the selected track instead of resuming the stale decoder.
- **Saved position belongs to the saved track.** Persist a track ID with the
  position, or reset the position when the selected track changes. Finishing
  `b`, appending `c`, and relaunching must not prepare `c` at `b`'s end
  position. Restore the offset only for the track it belongs to.
- **Pruning keeps the cursor, including deleting the displayed final track.**
  Shift by removed predecessors, preserve a past-end cursor, and stop or
  reselect the final track when the item currently displayed is pruned. Do not
  leave the removed track in the service state.
- **Delete the transitional mode and its oracle.** Remove `QueueRulesMode` and
  the default-mode branches once T008 owns desktop queue, transport and
  persistence together. Delete `LegacyPlaybackQueue573ae10.kt` and the
  differential test with the mode; keep the queue vector and past-end tests,
  switched to the single desktop implementation.
