# Decisions

- {"decision": "M002 is the last cleanup mission. The app has no users: no persisted-data compatibility, migrations or legacy readers, including the old backup format.", "id": "owner-last-mission"}
- {"decision": "CHANGELOG.md is out of scope; the owner deletes it.", "id": "changelog-excluded"}
- {"decision": "The Mornye name and iOS-inspired design notes stay; a rebrand is later.", "id": "brand"}
- {"decision": "Only English, Arabic and French. Reduction and translation are separate tickets; translation is last.", "id": "languages"}
- {"decision": "No non-blocking findings in any ticket.", "id": "zero-leftover"}
- {"decision": "Android AAudio ExclusiveOutput, path_keys.rs key building, called FFI exports, Cast and self-update permissions, both patches and the LGPL licence text are live and stay.", "id": "live-code"}
- {"decision": "Everything committed is in English except app translation content and test data.", "id": "english"}
- {"decision": "Browser User-Agent strings, Linux-kernel references in usb_audio and vendored rustix and libusb1-sys stay.", "id": "kept-for-now"}
- {"decision": "The approved plan is committed and pushed alone, then work stops until the owner orders execution. During execution each task is one commit; pushing needs owner authorization.", "id": "commit-rule"}
- {"decision": "No Android device testing: on-device behaviour is reported as unverified.", "id": "device"}
- {"decision": "Execution order is the ticket list order: languages-reduction, telegram-removal, funding-and-donate-removal, preference-migrations-removal, database-migrations-removal, windows-keys-and-settings-removal, network-storage-leftovers-removal, desktop-renames, wording-sweep-app, wording-sweep-tests-and-docs, dead-dart-removal, dead-rust-removal, dependencies-and-patches-prune, assets-prune, android-leftovers, l10n-unused-keys, translation-100-percent. depends_on records artifact dependencies.", "id": "order"}
- {"decision": "The save/remove offline copy feature and the playing-source label are retired: only a network:// origin could create one. A producer is a supported user action in the app; compatibility imports, serializers and tests are not producers.", "id": "offline-copy-retired"}
- {"decision": "The Arabic and French language files are translated 100 percent by AI. No value in them stays English, names and acronyms included; only values without letters are exempt. No native-speaker review is available.", "id": "translation-100"}
- {"decision": "Translation is written by AI; nothing is downloaded to the laptop for it.", "id": "offline-translation"}
- {"decision": "Owner instruction: text written in code stays in code and is not moved into the language files; translation is for the Arabic and French language files, with nothing beyond what was asked. Such code text is shown in English in every language.", "id": "code-text-stays"}
- {"decision": "Planner interpretation of that instruction, disclosed to the owner and not separately confirmed: Android resource strings, including widget text, are not translated.", "id": "android-resources-excluded"}
