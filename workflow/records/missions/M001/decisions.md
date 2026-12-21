# Decisions

- "Keep project source version and kept dependency versions from the 5.5.5 baseline; remove only dependencies and code for deleted features and platforms."
- "Leave existing user databases and stored data intact and ignore legacy rows safely; do not add destructive migrations."
- "Keep Cast and Android Auto, including shared local-network permissions and native dependencies."
- "Keep shared widgets used by phone screens even when stored in desktop-named files."
- "Publish only the arm64-v8a APK; remove arm32 and universal APK artifacts and updater fallbacks."
- "CI and release workflows run only the Android arm64 path plus shared Dart/Rust checks; the workflow integrity job is preserved."
