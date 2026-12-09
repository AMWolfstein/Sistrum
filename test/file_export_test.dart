import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/services/file_export.dart';
import 'package:share_plus/share_plus.dart';

void main() {
  for (final status in ShareResultStatus.values) {
    test('export reports the share result (${status.name})', () async {
      final file = File('backup.sflb');
      ShareParams? shared;
      final exported = await exportGeneratedFile(
        file,
        'Backup',
        share: (params) async {
          shared = params;
          return ShareResult('', status);
        },
      );
      expect(shared?.files?.single.path, file.path);
      expect(shared?.text, 'Backup');
      expect(exported, status != ShareResultStatus.dismissed);
    });
  }

  test('a share failure reaches the calling screen', () async {
    await expectLater(
      exportGeneratedFile(
        File('backup.sflb'),
        'Backup',
        share: (_) async => throw StateError('share failed'),
      ),
      throwsA(isA<StateError>()),
    );
  });
}
