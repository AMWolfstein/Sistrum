---
name: code-navigation
description: "Navigate this repository with CodeGraphContext, native/resource/Bash adapters and direct LSP definitions/references/document symbols, preserving coverage and confidence limits without workflow gates."
---

# Code navigation

Use when tracing code, callers, native boundaries or resources. Start with the
known file/symbol and widen only as needed. Run from the repository root:

```sh
python3 workflow/codegraph/code_tools.py update
python3 workflow/codegraph/code_tools.py query --file lib/theme/sistrum_theme.dart
python3 workflow/codegraph/code_tools.py query --symbol SistrumTheme --limit 30
```

Refresh the ignored `.work/codegraph/map.json` if missing or after edits; the graph itself lives
in ignored `.work/codegraph/cgc/`. Updates are incremental (unchanged files are not reparsed) and a
failed update keeps the last valid graph, reported as `stale` in the update output. The map is a
saved snapshot, with no freshness gate. Workflow files (`workflow/`, `.agents/`, `.specify/`) are
excluded from application maps; add `--workflow` only for workflow maintenance. Reuse it during unchanged-file
inspection. A limited `update --paths FILE ...` replaces the saved scope; check
`scope.selected_only` and the recorded input list before claiming full coverage.
Read query totals and raise `--limit` when results are truncated.

CodeGraphContext (CGC) supplies static symbols and calls/imports/inheritance/containment relationships; resource and Bash adapters add
structured links and parse-only shell evidence. Native bindings/platform-channel
records are candidates, not verified runtime calls. Relationships marked inferred
remain inferred. Open the referenced source and build/registration code before
making cross-language conclusions. Generated/dynamic paths and unsupported file
formats remain coverage gaps. Missing references do not prove dead code.

For semantic verification of the indexed snapshot, use the existing LSP client on a server already
on `PATH`:

```sh
python3 workflow/codegraph/code_tools.py lsp symbols --file lib/theme/sistrum_theme.dart --depth 1
python3 workflow/codegraph/code_tools.py lsp definition --file lib/theme/sistrum_theme.dart --symbol SistrumTheme --body
python3 workflow/codegraph/code_tools.py lsp references --file lib/theme/sistrum_theme.dart --symbol SistrumTheme
python3 workflow/codegraph/code_tools.py lsp version
```

Do not update the mirror while an LSP query is running. Servers run read-only in the private
mirror and results are repo-relative. `UNAVAILABLE` means no server/unsupported file; `PARTIAL`
means timeout, unknown symbol or an unmappable result. Never read an empty list from a partial query
as “no references”. Missing SDKs, incomplete snapshot dependencies and unsupported servers must be
reported explicitly. Only servers actually exercised may be claimed verified; fall back to read-only
source inspection when unavailable.

Use [audit](../audit/SKILL.md) for the diagnostic scans. None of these navigation
commands requires a plan, task, reviewer, source change, commit or push.

## Understanding a codebase and a change's blast radius

Adapted from the Codebase Onboarding Engineer (Agency Agents) and ds-blast-radius (DeepSeek Stack).

- To learn an unfamiliar area, state only what the inspected source shows: list the entry points and
  manifests, trace one real path (caller → callee → data in/out) naming the files, and separate
  public interfaces from internals. Quote symbol and config names exactly; say "not visible in the
  code I inspected" instead of guessing.
- Before a risky change, `query --symbol NAME` for callers and dependents, then look where static
  analysis stops: native/FFI/JNI and platform channels, generated code, persisted formats, timing
  and teardown. Grade each safety fact: stated < pointed at a file/line < failure path traced <
  checked by running code < reproduced in the app, and push the key fact to "checked by running code".
- Relationships between code and tests come from `code_tools.py tests` (direct/confirmed, inferred,
  import-only, indirect, shared/uncertain) plus direct source reading; an absent edge is UNVERIFIED,
  not proof of no relationship. `tests --code FILE` is the reverse affected-test view.
