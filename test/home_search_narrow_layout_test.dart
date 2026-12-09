import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:sistrum/utils/adaptive_layout.dart';
import 'package:sistrum/widgets/app_search_field.dart';

import 'support/search_results_fixture.dart';

/// Android search page edges and field height at the three sizes upstream
/// checks: a phone in portrait and landscape, and a portrait tablet.
void main() {
  for (final (name, size) in [
    ('phone', const Size(430, 1400)),
    ('landscape phone', const Size(932, 430)),
    ('portrait tablet', const Size(800, 1280)),
  ]) {
    for (final sistrum in [false, true]) {
      final style = sistrum ? 'Sistrum' : 'Material';
      testWidgets('$style search keeps its page margin on a $name', (
        tester,
      ) async {
        await pumpSearchFixture(tester, size: size, sistrum: sistrum);
        expect(find.text('Found artist 0'), findsOneWidget);

        final field = find.byType(AppSearchField);
        expect(field, findsOneWidget);
        final rect = tester.getRect(field);
        final context = tester.element(field);
        // A Sistrum page keeps 20 pt at its sides; Material keeps 16. The
        // value is literal so a move back to 24 fails here.
        final pageMargin = sistrum ? 20.0 : 16.0;
        expect(rect.left, closeTo(pageMargin + homeContentInset(context), 0.5));
        expect(rect.height, greaterThan(AppSearchField.toolbarHeight));
        expect(tester.takeException(), isNull);
      });
    }
  }
}
