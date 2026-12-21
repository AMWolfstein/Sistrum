import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/models/equalizer_settings.dart';
import 'package:mornye/providers/equalizer_provider.dart';
import 'package:mornye/screens/equalizer_screen.dart';
import 'package:mornye/services/playback_equalizer.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/app_switch.dart';
import 'package:mornye/widgets/desktop/desktop_push_button.dart';
import 'package:mornye/widgets/settings_group.dart';
import 'package:shared_preferences/shared_preferences.dart';

Future<ProviderContainer> _pump(
  WidgetTester tester, {
  required bool mornye,
  required bool desktop,
}) async {
  tester.view.physicalSize = const Size(1400, 3000);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  final container = ProviderContainer();
  addTearDown(container.dispose);
  await tester.pumpWidget(
    UncontrolledProviderScope(
      container: container,
      child: MaterialApp(
        theme: mornye ? MornyeTheme.build(Brightness.dark) : ThemeData(),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: const EqualizerScreen(),
      ),
    ),
  );
  await tester.pumpAndSettle();
  return container;
}

void main() {
  setUp(() {
    SharedPreferences.setMockInitialValues({});
    playbackEqualizer.value = const EqualizerSettings();
    playbackEqualizerError.value = null;
  });

  for (final (mornye, desktop) in [(true, false), (false, false)]) {
    testWidgets('mornye $mornye on desktop $desktop edits a filter with '
        'its own sliders', (tester) async {
      final container = await _pump(tester, mornye: mornye, desktop: desktop);
      container
          .read(equalizerProvider.notifier)
          .update(
            const EqualizerSettings(
              parametric: true,
              filters: [EqualizerFilter(frequency: 220, gain: -2)],
            ),
          );
      await tester.pumpAndSettle();
      await tester.tap(find.text('220 Hz'));
      await tester.pumpAndSettle();
      expect(find.byType(DesktopPushButton), findsNothing);
      expect(find.text('Remove filter'), findsOneWidget);
    });

    testWidgets('mornye $mornye on desktop $desktop keeps its layout', (
      tester,
    ) async {
      await _pump(tester, mornye: mornye, desktop: desktop);
      expect(find.byType(SettingsGroup), findsWidgets);
      expect(find.byType(AppSwitch), findsWidgets);
      expect(tester.takeException(), isNull);
    });
  }
}
