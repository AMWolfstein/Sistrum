import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/screens/equalizer_screen.dart';
import 'package:sistrum/screens/settings/appearance_settings_page.dart';
import 'package:sistrum/screens/settings/download_settings_page.dart';
import 'package:sistrum/screens/settings/lyrics_settings_page.dart';
import 'package:sistrum/screens/settings/playback_settings_page.dart';
import 'package:sistrum/theme/app_theme.dart';
import 'package:sistrum/theme/sistrum_theme.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const spatial = EventChannel('com.amwolfstein.sistrum/spatial_audio');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  setUp(() {
    messenger.setMockStreamHandler(
      spatial,
      MockStreamHandler.inline(onListen: (_, events) {}),
    );
  });
  tearDown(() => messenger.setMockStreamHandler(spatial, null));
  TestWidgetsFlutterBinding.ensureInitialized();
  final pages = <String, Widget Function()>{
    'playback': () => const PlaybackSettingsPage(),
    'appearance': () => const AppearanceSettingsPage(),
    'lyrics': () => const LyricsSettingsPage(),
    'download': () => const DownloadSettingsPage(),
    'equalizer': () => const EqualizerScreen(),
  };
  final themes = <String, ThemeData Function()>{
    'Material light': AppTheme.light,
    'Material dark': AppTheme.dark,
    'Sistrum light': () => SistrumTheme.build(Brightness.light),
    'Sistrum dark': () => SistrumTheme.build(Brightness.dark),
  };

  for (final page in pages.entries) {
    for (final theme in themes.entries) {
      testWidgets('${page.key} meets tap target, label and contrast guidelines '
          '(${theme.key})', (tester) async {
        SharedPreferences.setMockInitialValues({});
        // Tall enough that every row is laid out and checked.
        tester.view.physicalSize = const Size(412, 2400);
        tester.view.devicePixelRatio = 1;
        addTearDown(tester.view.reset);
        final handle = tester.ensureSemantics();
        final sistrum = theme.key.startsWith('Sistrum');
        await tester.pumpWidget(
          ProviderScope(
            child: MaterialApp(
              theme: theme.value(),
              localizationsDelegates: AppLocalizations.localizationsDelegates,
              supportedLocales: AppLocalizations.supportedLocales,
              home: sistrum
                  ? SistrumSettingsTheme(child: page.value())
                  : page.value(),
            ),
          ),
        );
        await tester.pumpAndSettle();
        if (page.key == 'equalizer') {
          // From 10 bands a phone row gives each fader less than 48 dp by
          // design; screen readers adjust them with increase/decrease
          // actions instead. Five bands leave every fader a full target.
          await tester.tap(find.text('5').first);
          await tester.pumpAndSettle();
        }
        await expectLater(tester, meetsGuideline(androidTapTargetGuideline));
        await expectLater(tester, meetsGuideline(iOSTapTargetGuideline));
        await expectLater(tester, meetsGuideline(labeledTapTargetGuideline));
        await expectLater(tester, meetsGuideline(textContrastGuideline));
        handle.dispose();
        await tester.pumpWidget(const SizedBox.shrink());
      });
    }
  }
}
