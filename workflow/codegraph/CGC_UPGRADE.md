> Historical upstream reference; use ../README.md for Horus commands and paths.

# Upgrading the pinned CodeGraphContext

The workflow pins CGC (`requirements.txt`, `cgc_adapter.PINNED`) and replaces or wraps CGC functions only while
their SHA-256 fingerprints match (`cgc_compat.py`). A new CGC therefore **never changes results silently**: the
speedups and the in-place update switch off and CGC runs unmodified. Upgrade deliberately:

1. **Work on a branch and a scratch store.** `export CGC_STORE=/tmp/cgc-upgrade` and use a throw-away venv:
   `python3 workflow/work.py setup` after editing `requirements.txt` to the candidate version.
2. **See what moved.** `python3 workflow/codegraph/cgc_adapter.py compat` lists each fingerprinted function as
   matching or changed. Nothing to fix when everything matches; the engine tests below still must pass.
3. **For every changed fingerprint:** read the new source of that function, decide whether the replacement in
   `cgc_speedups.py`, `cgc_parallel.py`, `cgc_incremental.py` or the SQLite engine (`cgc_sqlite.py`) is still
   correct, adapt it, then record the new hash in `cgc_compat.py`. The six writer methods in
   `cgc_incremental.WRITER_METHODS` and `GraphBuilder.update_file_in_graph` are the ones the in-place update depends on.
4. **Prove equivalence.** Run, in the managed interpreter, `python3 -m unittest test_cgc_engine test_cgc_adapter`.
   `test_optimized_pipeline_builds_the_same_graph_as_plain_cgc` and
   `test_changed_source_marks_graph_stale_and_incremental_update_equals_full_rebuild` fail if the optimized or
   in-place graph differs from plain CGC / a full rebuild.
5. **Compare on a real repository.** Build twice (`CGC_OPTIMIZE=0` and default) and diff nodes and edges, then touch one file
   and compare the in-place result with a full rebuild (delete the store directory `.work/codegraph/cgc`, or call
   `cgc_adapter.index(root, paths, force=True)` from Python; the CLI has no force flag). Any difference blocks the upgrade.
6. **Bump** `PINNED` and the fingerprints together, run the whole suite, and expect every existing graph to rebuild
   once (the adapter version is part of the scope key).
7. **Rollback:** restore `requirements.txt`, `cgc_adapter.PINNED` and the `cgc_compat.py` fingerprints together (one `git revert`
   of the upgrade commit does it). A candidate version that differs from `PINNED` is *refused* (indexing stops with a
   version message); only a matching version with different function hashes runs unmodified. Stores built by the other
   version rebuild on first use.

Until step 3 is done for a changed function, the safe state is automatic: `compatible: false`, plain CGC, full rebuilds.
