import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/services/history_database.dart';
import 'package:sistrum/services/library_schema.dart';

void main() {
  test('native History writers accept the current Dart History schema', () {
    final kotlin = File(
      'android/app/src/main/kotlin/com/amwolfstein/sistrum/NativeHistoryStore.kt',
    ).readAsStringSync();
    final nativeVersion = RegExp(
      r'HISTORY_SCHEMA_VERSION = (\d+)',
    ).firstMatch(kotlin);
    expect(int.parse(nativeVersion!.group(1)!), HistoryDatabase.schemaVersion);
    final rust = File(
      'rust_backend/crates/mobile/src/native_backup.rs',
    ).readAsStringSync();
    final backupVersion = RegExp(r'if version != (\d+)').firstMatch(rust);
    expect(int.parse(backupVersion!.group(1)!), HistoryDatabase.schemaVersion);
  });

  test('mobile native ingestion accepts the current Dart Library schema', () {
    final source = File(
      'rust_backend/crates/mobile/src/native_library.rs',
    ).readAsStringSync();
    final version = RegExp(
      r'const SCHEMA_VERSION: i64 = (\d+);',
    ).firstMatch(source);
    expect(int.parse(version!.group(1)!), LibrarySchema.version);
  });
}
