import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/services/streaming/stream_playlist.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/desktop/desktop_push_button.dart';
import 'package:mornye/widgets/expressive_button.dart';
import 'package:mornye/widgets/radio/radio_add_station_sheet.dart';
import 'package:mornye/widgets/radio/radio_services.dart';

Future<void> _pump(WidgetTester tester, {required bool desktop}) async {
  await tester.binding.setSurfaceSize(const Size(720, 900));
  addTearDown(() => tester.binding.setSurfaceSize(null));
  await tester.pumpWidget(
    ProviderScope(
      overrides: [
        radioStreamProbeProvider.overrideWithValue(
          (url) async => PlaylistStreamProbe(
            url: url,
            format: StreamPlaylistFormat.m3u,
            candidates: [
              StreamCandidate(
                Uri.parse('https://a.example.com/high'),
                title: 'High',
              ),
              StreamCandidate(
                Uri.parse('https://a.example.com/low'),
                title: 'Low',
              ),
            ],
          ),
        ),
      ],
      child: MaterialApp(
        theme: MornyeTheme.build(Brightness.dark),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: const Scaffold(body: RadioAddStationForm()),
      ),
    ),
  );
  await tester.pump();
}

void main() {
  testWidgets('a phone keeps the full-width buttons', (tester) async {
    await _pump(tester, desktop: false);

    expect(
      find.byKey(const ValueKey('radio-add-station-desktop')),
      findsNothing,
    );
    expect(find.byType(DesktopPushButton), findsNothing);
    expect(find.byType(ExpressiveButton), findsOne);
  });
}
