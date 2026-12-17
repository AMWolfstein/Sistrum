# M003 implementation strategy

- Order: T001 to T006, one commit per task. Author: Ptah. Independent review: Anubis. Coordination and close: Horus.
- Before edits use CGC for blast radius; refresh the graph afterwards.
- Verification per task: baseline Gradle checks plus host JNI build and the full app unit suite (`checks.json`).
- Full lint is not run per task (user decision from M002: it takes hours on this machine).
- Device tests only if a phone or emulator is already available and authorized; otherwise report as not executed.
- T006 additionally: migration test from the previous schema, minified prod release build, and a final `git grep -i airmedy` with every remaining hit explained.
