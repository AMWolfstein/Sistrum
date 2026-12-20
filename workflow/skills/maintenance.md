# Workflow maintenance — explicit owner request only
Default development and Code Health treat workflow/ as protected infrastructure. This separate mode runs workflow tests only when requested; no application task can modify these files. Preserve byte-for-byte CGC sources, requirements, config and compatible state.py. Recompute hash verification from original archive, not edited files. Don't import old missions, registry, findings or graph state into a clean install. No remote skill fetch. Keep workflow-only changes separate from application commits. Do not silently replace existing custom hooks. Use local smoke tests; don't report CGC indexing as validated if dependencies unavailable.

## Full bundled skills — on-demand references
Read the complete selected skills in the routed stage packet. Open additional relevant companions only as needed; do not load all links. Local policy takes precedence.

- [gstack: complexity-killer](gstack/complexity-killer/SKILL.md)
