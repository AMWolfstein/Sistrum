import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/screens/track_metadata_edit_sheet.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/app_action_button.dart';
import 'package:mornye/widgets/app_bottom_sheet.dart';
import 'package:mornye/widgets/mornye_chrome.dart';

Future<void> _openAutoFill(WidgetTester tester, {required bool desktop}) async {
  tester.view.physicalSize = desktop
      ? const Size(1200, 1100)
      : const Size(430, 932);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  await tester.pumpWidget(
    ProviderScope(
      child: MaterialApp(
        theme: MornyeTheme.build(Brightness.dark),
        localizationsDelegates: appLocalizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: Builder(
          builder: (context) => Scaffold(
            body: TextButton(
              onPressed: () => showAppModalBottomSheet<bool>(
                context: context,
                isScrollControlled: true,
                dialogSize: AppDialogSize.wide,
                builder: (_) => EditMetadataSheet(
                  colorScheme: Theme.of(context).colorScheme,
                  initialValues: const {'title': 'Song'},
                  filePath: '/music/song.flac',
                  durationMs: 0,
                  artistTagMode: 'all',
                ),
              ),
              child: const Text('Open editor'),
            ),
          ),
        ),
      ),
    ),
  );
  await tester.tap(find.text('Open editor'));
  await _settle(tester);
  final header = find.text('Auto-fill from online');
  await tester.ensureVisible(header);
  await _settle(tester);
  await tester.tap(header);
  await _settle(tester);
}

// The cover probe keeps a spinner going, so settle by fixed pumps.
Future<void> _settle(WidgetTester tester) async {
  for (var i = 0; i < 12; i++) {
    await tester.runAsync(
      () => Future<void>.delayed(const Duration(milliseconds: 10)),
    );
    await tester.pump(const Duration(milliseconds: 100));
  }
}

void main() {
  testWidgets('a phone keeps its field chips and wide buttons', (tester) async {
    await _openAutoFill(tester, desktop: false);

    expect(find.byType(MornyeFilterChip), findsWidgets);
    expect(
      find.ancestor(
        of: find.text('Fetch from MusicBrainz'),
        matching: find.byType(AppActionButton),
      ),
      findsOneWidget,
    );
  });
}
