import 'dart:io';

import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/services/cover_store.dart';
import 'package:mornye/widgets/cached_cover_image.dart';

void main() {
  testWidgets('a cover without an image shows the placeholder', (tester) async {
    final directory = await tester.runAsync(
      () => Directory.systemTemp.createTemp('pending-cover-'),
    );
    var fetches = 0;
    final covers = CoverStore(
      directory: () async => directory!,
      fetch: (_, output) async {
        fetches++;
        await output.writeAsBytes([0xFF, 0xD8, 0xFF, 0]);
      },
    );
    Widget cover(String? source) => MaterialApp(
      home: pendingCover(
        source,
        covers: covers,
        placeholder: const Text('placeholder'),
        builder: (_) => Text('stored ${covers.indexedFile(source)}'),
      ),
    );
    try {
      for (final source in [
        null,
        'content://media/cover',
        '${directory!.path}/missing.jpg',
      ]) {
        await tester.pumpWidget(cover(source));
        expect(find.text('placeholder'), findsOneWidget, reason: source);
        expect(find.textContaining('stored'), findsNothing, reason: source);
      }
      expect(fetches, 0);
    } finally {
      await tester.pumpWidget(const SizedBox());
      await tester.runAsync(() async {
        await covers.dispose();
        await directory!.delete(recursive: true);
      });
    }
  });
}
