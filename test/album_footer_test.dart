import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:sistrum/l10n/app_localizations.dart';
import 'package:sistrum/models/track.dart';
import 'package:sistrum/theme/app_theme.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/track_detail_actions.dart';

void main() {
  for (final sistrum in [false, true]) {
    testWidgets(
      'album footer uses the ${sistrum ? 'Sistrum' : 'Material'} wording and '
      'style',
      (tester) async {
        await tester.pumpWidget(
          MaterialApp(
            theme: sistrum
                ? SistrumTheme.build(Brightness.light)
                : AppTheme.light(),
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            home: Builder(
              builder: (context) => Scaffold(
                body: CustomScrollView(
                  slivers: [
                    buildTrackListFooter(
                      context,
                      Theme.of(context).colorScheme,
                      [
                        const Track(
                          id: '1',
                          name: 'Song',
                          artistName: 'Artist',
                          albumName: 'Album',
                          duration: 180,
                          releaseDate: '2019-04-17',
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          ),
        );
        await tester.pumpAndSettle();

        final date = find.text('April 17, 2019');
        final count = find.text('1 song, 3 minutes');
        if (sistrum) {
          expect(date, findsOneWidget);
          expect(count, findsOneWidget);
          final style = tester.widget<Text>(count).style!;
          expect(style.fontSize, 15);
          expect(style.height, 20 / 15);
          expect(style.fontWeight, FontWeight.w400);
        } else {
          expect(find.text('17/04/2019'), findsOneWidget);
          expect(find.text('1 track • 3 min'), findsOneWidget);
          final style = tester
              .widget<Text>(find.text('1 track • 3 min'))
              .style!;
          expect(style.fontSize, 13);
          expect(style.fontWeight, FontWeight.w500);
        }
        expect(tester.takeException(), isNull);
      },
    );
  }
}
