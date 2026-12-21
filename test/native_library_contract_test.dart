import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/services/history_database.dart';
import 'package:mornye/services/library_row_mapper.dart';
import 'package:mornye/services/library_schema.dart';
import 'package:mornye/utils/path_match_keys.dart';

void main() {
  test('native History writers accept the current Dart History schema', () {
    final kotlin = File(
      'android/app/src/main/kotlin/com/zarz/mornye/NativeHistoryStore.kt',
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

  test(
    'native library fixtures preserve production Dart row and path codecs',
    () {
      final fixture =
          jsonDecode(
                File(
                  'test/fixtures/native_library_contract.json',
                ).readAsStringSync(),
              )
              as Map<String, dynamic>;
      for (final entry in fixture['rows'] as List) {
        final value = entry as Map<String, dynamic>;
        expect(
          LibraryRowMapper.encode(
            Map<String, dynamic>.from(value['input'] as Map),
            sourceId: 'source',
          ),
          value['expected'],
        );
      }
      for (final entry in fixture['paths'] as List) {
        final value = entry as Map<String, dynamic>;
        final input = value['input'] as String;
        final expected = (value['expected'] as List).cast<String>();
        final actual = buildPathMatchKeys(input).toList()..sort();
        if (input.startsWith(r'C:\')) {
          // Windows path-key generation was removed with desktop support;
          // legacy rows remain readable through the shared normalization.
          final filtered = expected
              .where((key) => !key.startsWith('windows-file:'))
              .toList();
          expect(actual, filtered, reason: input);
          expect(
            actual.where((key) => key.startsWith('windows-file:')),
            isEmpty,
            reason: input,
          );
        } else {
          expect(actual, expected, reason: input);
        }
      }
    },
  );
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
