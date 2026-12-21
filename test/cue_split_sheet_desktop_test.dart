import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/models/ffmpeg_models.dart';
import 'package:mornye/screens/track_metadata_screen.dart';
import 'package:mornye/theme/app_theme.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/desktop/desktop_push_button.dart';
import 'package:mornye/widgets/expressive_button.dart';

final _tracks = [
  for (var i = 1; i <= 3; i++)
    CueSplitTrackInfo(
      number: i,
      title: 'Track $i',
      artist: '',
      isrc: '',
      composer: '',
      startSec: (i - 1) * 100.0,
      endSec: i * 100.0,
    ),
];

void main() {
  Future<int> pumpSheet(
    WidgetTester tester, {
    required bool desktop,
    required bool mornye,
  }) async {
    var splits = 0;
    await tester.pumpWidget(
      MaterialApp(
        theme: mornye ? MornyeTheme.build(Brightness.dark) : AppTheme.light(),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: Scaffold(
          body: CueSplitSheet(
            album: 'Album',
            artist: 'Artist',
            tracks: _tracks,
            onSplit: () => splits++,
          ),
        ),
      ),
    );
    await tester.pump();
    return splits;
  }

  for (final mornye in [true, false]) {
    testWidgets(
      'mornye: $mornye keeps the full-width button and numbered discs',
      (tester) async {
        await pumpSheet(tester, desktop: false, mornye: mornye);
        expect(find.byKey(const ValueKey('cue-split-desktop')), findsNothing);
        expect(find.byType(CircleAvatar), findsNWidgets(3));
        expect(find.byType(ExpressiveButton), findsOneWidget);
        expect(find.byType(DesktopPushButton), findsNothing);
      },
    );
  }
}
