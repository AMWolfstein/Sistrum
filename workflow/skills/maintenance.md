# Workflow maintenance — explicit owner request only
Default development and Code Health treat workflow/ as protected infrastructure. This separate mode runs workflow tests only when requested; no application task can modify these files. Preserve byte-for-byte CGC sources, requirements, config and compatible state.py. Recompute hash verification from original archive, not edited files. Don't import old missions, registry, findings or graph state into a clean install. No remote skill fetch. Keep workflow-only changes separate from application commits. Do not silently replace existing custom hooks. Use local smoke tests; don't report CGC indexing as validated if dependencies unavailable.

For explicit upgrades from v1 or the earlier split v2 layout, preserve old registry in commit 1 and use `work records migrate` only in a separate records-only commit 2 after all active tasks and missions finish. No CGC source, manifest, state.py, app code or historic commits may change. Validate exact logical equivalence and archive evidence manifest; never claim missing logs were recovered unless embedded exact bytes match recorded SHA-256. See UPGRADE-v1.2.md.

## Full bundled skills — on-demand references
Read the complete selected skills in the routed stage packet. Open additional relevant companions only as needed; do not load all links. Local policy takes precedence.

- [gstack: complexity-killer](gstack/complexity-killer/SKILL.md)


Adaptive maintenance: use owner-approved maintenance suspend before changing workflow files for a reserved task; commit only workflow files, then maintenance resume. Keep the recovery ref and all ignored evidence. Never resume across application or records changes. Use records recover if a transaction journal indicates an interrupted write.
