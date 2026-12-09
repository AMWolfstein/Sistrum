import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:sistrum/controllers/clickable_metadata.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/sistrum_chrome.dart' show SistrumGlassPanel;

Widget _app(
  Locale locale,
  void Function(BuildContext) onPressed, {
  bool sistrum = false,
}) => ProviderScope(
  child: MaterialApp(
    theme: sistrum ? SistrumTheme.build(Brightness.light) : null,
    locale: locale,
    localizationsDelegates: appLocalizationsDelegates,
    supportedLocales: AppLocalizations.supportedLocales,
    home: Builder(
      builder: (context) => Scaffold(
        body: TextButton(
          onPressed: () => onPressed(context),
          child: const Text('Open'),
        ),
      ),
    ),
  ),
);

void main() {
  setUp(() => SharedPreferences.setMockInitialValues({}));

  testWidgets('an album that cannot be found names it in the app language', (
    tester,
  ) async {
    await tester.pumpWidget(
      _app(
        const Locale('en'),
        (context) => navigateToAlbum(context, albumName: 'Example Album'),
      ),
    );
    await tester.tap(find.text('Open'));
    await tester.pumpAndSettle();
    expect(find.text('Album information not available'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('Go to artist on a song without an artist says so', (
    tester,
  ) async {
    await tester.pumpWidget(
      _app(
        const Locale('en'),
        (context) => navigateToArtistCredits(context, artistNames: ' '),
      ),
    );
    await tester.tap(find.text('Open'));
    await tester.pumpAndSettle();
    expect(find.text('Artist information not available'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('the message uses the Sistrum glass in the Sistrum style', (
    tester,
  ) async {
    await tester.pumpWidget(
      _app(
        const Locale('en'),
        (context) => navigateToArtistCredits(context, artistNames: ' '),
        sistrum: true,
      ),
    );
    await tester.tap(find.text('Open'));
    await tester.pumpAndSettle();
    final message = find.text('Artist information not available');
    expect(message, findsOneWidget);
    expect(
      find.ancestor(of: message, matching: find.byType(SistrumGlassPanel)),
      findsOneWidget,
    );
    await tester.pumpWidget(const SizedBox());
  });
}
