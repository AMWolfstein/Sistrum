import 'package:audio_service/audio_service.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:mornye/controllers/player_metadata_controller.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/models/automix_options.dart';
import 'package:mornye/models/settings.dart';
import 'package:mornye/models/theme_settings.dart';
import 'package:mornye/providers/settings_provider.dart';
import 'package:mornye/screens/settings/playback_settings_page.dart';
import 'package:mornye/services/music_player_runtime.dart';
import 'package:mornye/services/playback_deck.dart';
import 'package:mornye/theme/app_theme.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/utils/settings_search_catalog.dart';
import 'package:mornye/widgets/app_slider.dart';
import 'package:mornye/widgets/audio_info_sheet.dart';
import 'package:mornye/widgets/automix_settings.dart';
import 'package:mornye/widgets/playback_normalization_settings.dart';
import 'package:mornye/widgets/settings_group.dart';

/// Stored settings of the USB and DAP outputs, which the FFaudio engine lacks.
const _stored = AppSettings(
  usbBitPerfect: true,
  usbDirect: true,
  dapExclusive: true,
  playbackNormalization: true,
  playbackNormalizationBoost: true,
  autoMix: true,
  autoMixEffect: AutoMixEffect.custom,
);

void _engine(bool ffaudio) {
  final defined = playbackFFaudioEngine.value;
  playbackFFaudioEngine.value = ffaudio;
  addTearDown(() => playbackFFaudioEngine.value = defined);
}

Future<ProviderContainer> _pumpPage(
  WidgetTester tester, {
  bool mornye = false,
  AppSettings settings = const AppSettings(),
}) async {
  SharedPreferences.setMockInitialValues({});
  tester.view.physicalSize = const Size(1200, 6000);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  debugAndroidAudioSettingsOverride = true;
  addTearDown(() => debugAndroidAudioSettingsOverride = null);
  final container = ProviderContainer(
    overrides: [initialSettingsProvider.overrideWithValue(settings)],
  );
  addTearDown(container.dispose);
  await tester.pumpWidget(
    UncontrolledProviderScope(
      container: container,
      child: MaterialApp(
        theme: mornye
            ? MornyeTheme.build(Brightness.dark, accent: MornyeAccent.blue)
            : AppTheme.light(),
        locale: const Locale('en'),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: const PlaybackSettingsPage(),
      ),
    ),
  );
  await tester.pumpAndSettle();
  return container;
}

/// The switch titled [title], scrolled into the tree.
Future<SettingsSwitchItem> _switch(WidgetTester tester, String title) async {
  final finder = find.byWidgetPredicate(
    (widget) => widget is SettingsSwitchItem && widget.title == title,
  );
  await tester.scrollUntilVisible(
    finder,
    300,
    scrollable: find.byType(Scrollable).first,
  );
  await tester.pumpAndSettle();
  return tester.widget<SettingsSwitchItem>(finder);
}

void main() {
  test('skip silence defaults to off and round-trips through JSON', () {
    expect(const AppSettings().skipSilence, isFalse);
    expect(AppSettings.fromJson(const {}).skipSilence, isFalse);
    final on = const AppSettings().copyWith(skipSilence: true);
    expect(on.toJson()['skipSilence'], isTrue);
    expect(AppSettings.fromJson(on.toJson()).skipSilence, isTrue);
  });

  testWidgets('settings search lists skip silence on Android only', (
    tester,
  ) async {
    _engine(true);
    await tester.pumpWidget(
      const MaterialApp(
        locale: Locale('en'),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: Scaffold(),
      ),
    );
    final l10n = AppLocalizations.of(tester.element(find.byType(Scaffold)));
    bool listed({required bool androidAudio}) => SettingsSearchCatalog(
      l10n,
      androidAudio: androidAudio,
    ).playback.any((entry) => entry.title == l10n.skipSilence);
    expect(listed(androidAudio: true), isTrue);
    expect(listed(androidAudio: false), isFalse);
  });

  for (final mornye in [false, true]) {
    testWidgets('skip silence works with the engine alone ($mornye)', (
      tester,
    ) async {
      _engine(true);
      final container = await _pumpPage(tester, mornye: mornye);
      final item = await _switch(tester, 'Skip silence');
      expect((item.value, item.enabled), (false, true));
      expect(item.subtitle, startsWith('Jumps over silent parts of songs.'));
      expect(item.subtitle, isNot(contains('new playback engine')));
      await tester.tap(find.text('Skip silence'));
      await tester.pumpAndSettle();
      expect(container.read(settingsProvider).skipSilence, isTrue);
      expect(tester.takeException(), isNull);
    });
  }

  testWidgets('skip silence says AutoMix suspends it', (tester) async {
    _engine(true);
    await _pumpPage(
      tester,
      settings: const AppSettings(autoMix: true, skipSilence: true),
    );
    final item = await _switch(tester, 'Skip silence');
    expect(item.subtitle, endsWith('Off while AutoMix is on.'));
  });

  testWidgets('with the old engine skip silence needs the new one', (
    tester,
  ) async {
    _engine(false);
    await _pumpPage(tester);
    final item = await _switch(tester, 'Skip silence');
    expect(item.enabled, isFalse);
    expect(item.subtitle, contains('Turn on the new playback engine'));
  });

  testWidgets('the compact player says why it is greyed', (tester) async {
    _engine(true);
    await _pumpPage(tester, mornye: true, settings: _stored);
    final compact = await _switch(tester, 'Compact player');
    expect(compact.enabled, isFalse);
    expect(compact.subtitle, endsWith('\n\nNot used by the Mornye style.'));
  });

  for (final ffaudio in [true, false]) {
    testWidgets('stored USB and DAP settings and the controls '
        '(new engine: $ffaudio)', (tester) async {
      _engine(ffaudio);
      await _pumpPage(tester, settings: _stored);
      for (final title in [
        'Volume normalization',
        'Volume boost',
        'Gapless playback',
        'AutoMix',
        'Pause when muted',
      ]) {
        final finder = find.byWidgetPredicate(
          (widget) =>
              widget is SettingsSwitchItem &&
              widget.title ==
                  (title == 'Volume boost'
                      ? AppLocalizations.of(
                          tester.element(find.byType(PlaybackSettingsPage)),
                        ).playbackNormalizationBoost
                      : title),
        );
        await tester.scrollUntilVisible(
          finder,
          300,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        final row = tester.widget<SettingsSwitchItem>(finder);
        // Gapless has no say while AutoMix mixes every boundary.
        final gapless =
            title == 'Gapless playback' && !_stored.autoMixAlbumsStraight;
        expect(row.enabled, ffaudio && !gapless, reason: title);
        expect(
          row.subtitle!.contains('Off while bit-perfect output is on.'),
          !ffaudio,
          reason: title,
        );
      }
    });

    testWidgets('stored USB and DAP settings and the AutoMix options and '
        'normalization (new engine: $ffaudio)', (tester) async {
      _engine(ffaudio);
      await _pumpPage(tester, settings: _stored);
      expect(
        tester
            .widget<PlaybackNormalizationSettings>(
              find.byType(PlaybackNormalizationSettings),
            )
            .enabled,
        ffaudio,
      );
      await tester.scrollUntilVisible(
        find.text('Transition effect'),
        300,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      final sliders = tester.widgetList<AppSlider>(
        find.descendant(
          of: find.byType(AutoMixSettings),
          matching: find.byType(AppSlider),
        ),
      );
      expect(sliders, isNotEmpty);
      expect(sliders.every((slider) => slider.onChanged != null), ffaudio);
      // Albums played straight through.
      final albums = find.byWidgetPredicate(
        (widget) =>
            widget is SettingsSwitchItem &&
            widget.title ==
                AppLocalizations.of(
                  tester.element(find.byType(PlaybackSettingsPage)),
                ).autoMixAlbumsStraight,
      );
      await tester.scrollUntilVisible(
        albums,
        -200,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      expect(tester.widget<SettingsSwitchItem>(albums).enabled, ffaudio);
    });

    testWidgets('stored USB and DAP settings and the audio info sheet '
        '(new engine: $ffaudio)', (tester) async {
      _engine(ffaudio);
      final before = musicPlayerRuntime.settings;
      musicPlayerRuntime.configure(_stored);
      addTearDown(() => musicPlayerRuntime.configure(before));
      final metadata = PlayerMetadataController(
        readMetadata: (_) async => const {'format': 'flac'},
      );
      addTearDown(metadata.dispose);
      await metadata.load(
        const MediaItem(
          id: 'track',
          title: 'Track',
          extras: {'source': 'https://example.test/song.flac'},
        ),
      );
      await tester.pumpWidget(
        ProviderScope(
          child: MaterialApp(
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            home: Builder(
              builder: (context) => TextButton(
                onPressed: () =>
                    showAudioInfoSheet(context, metadata: metadata),
                child: const Text('open'),
              ),
            ),
          ),
        ),
      );
      final l10n = AppLocalizations.of(tester.element(find.text('open')));
      await tester.tap(find.text('open'));
      await tester.pumpAndSettle();
      await tester.scrollUntilVisible(
        find.text(l10n.libraryPlaybackNormalization),
        200,
        scrollable: find.byType(Scrollable).last,
      );
      expect(
        find.text(l10n.audioInfoBypassed),
        ffaudio ? findsNothing : findsOneWidget,
      );
      expect(find.text(l10n.usbBitPerfect), findsNWidgets(ffaudio ? 0 : 1));
    });
  }
}
