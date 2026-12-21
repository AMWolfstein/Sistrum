import 'package:cupertino_ui/cupertino_ui.dart' show CupertinoIcons;
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/app_choice_chip.dart';

Widget _app({required bool mornye, required Widget child}) => ProviderScope(
  child: MaterialApp(
    theme: mornye ? MornyeTheme.build(Brightness.dark) : ThemeData(),
    home: Scaffold(body: Center(child: child)),
  ),
);

void main() {
  testWidgets('phones keep their chips', (tester) async {
    // A Mornye phone keeps the tall tinted pill with its check.
    await tester.pumpWidget(
      _app(
        mornye: true,
        child: AppChoiceChip(
          label: const Text('Songs'),
          selected: true,
          singleChoice: true,
          onSelected: (_) {},
        ),
      ),
    );
    expect(find.byIcon(CupertinoIcons.check_mark), findsOneWidget);
    expect(tester.getSize(find.byType(AppChoiceChip)).height, greaterThan(24));
  });
}
