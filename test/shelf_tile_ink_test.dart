import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/shelf_tile_ink.dart';

Future<InkWell> _ink(WidgetTester tester, {required bool desktop}) async {
  await tester.pumpWidget(
    MaterialApp(
      theme: SistrumTheme.build(Brightness.dark),
      home: Scaffold(
        body: Center(
          child: ShelfTileInk(
            onTap: () {},
            onLongPress: () {},
            borderRadius: BorderRadius.circular(10),
            child: const SizedBox.square(dimension: 100),
          ),
        ),
      ),
    ),
  );
  return tester.widget<InkWell>(find.byType(InkWell));
}

void main() {
  testWidgets('a phone keeps its ink and its long press', (tester) async {
    final ink = await _ink(tester, desktop: false);
    expect(ink.hoverColor, isNull);
    expect(ink.splashFactory, isNull);
    expect(ink.onLongPress, isNotNull);
  });
}
