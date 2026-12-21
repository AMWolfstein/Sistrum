import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/theme/app_theme.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/app_content_card.dart';
import 'package:mornye/widgets/error_card.dart';
import 'package:mornye/widgets/expressive_button.dart';

Future<void> _pump(
  WidgetTester tester, {
  required bool mornye,
  required WidgetBuilder builder,
}) async {
  await tester.pumpWidget(
    ProviderScope(
      child: MaterialApp(
        theme: mornye ? MornyeTheme.build(Brightness.dark) : AppTheme.light(),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: Scaffold(body: Builder(builder: builder)),
      ),
    ),
  );
  await tester.pump();
}

Widget _empty(VoidCallback onAdd) => EmptyState(
  icon: Icons.folder_open,
  title: 'No folders',
  message: 'Add a folder to list what is inside.',
  action: ExpressiveButton(
    icon: const Icon(Icons.add),
    onPressed: onAdd,
    child: const Text('Add Folder'),
  ),
);

void main() {
  for (final mornye in [true, false]) {
    testWidgets('the card and the picture stay (Mornye: $mornye)', (
      tester,
    ) async {
      await _pump(
        tester,
        mornye: mornye,
        builder: (context) => Column(
          children: [
            Expanded(child: _empty(() {})),
            ErrorCard(
              error: 'Could not reach the server',
              colorScheme: Theme.of(context).colorScheme,
              onRetry: () {},
            ),
          ],
        ),
      );

      expect(find.byType(AppContentCard), findsOneWidget);
      expect(find.byType(ExpressiveButton), findsNWidgets(2));
      expect(tester.takeException(), isNull);
    });
  }
}
