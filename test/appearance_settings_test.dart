import 'package:cupertino_ui/cupertino_ui.dart' show CupertinoIcons;
import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/models/theme_settings.dart';
import 'package:sistrum/providers/runtime_profile_provider.dart';
import 'package:sistrum/providers/theme_provider.dart';
import 'package:sistrum/screens/settings/appearance_settings_page.dart';
import 'package:sistrum/theme/dynamic_color_wrapper.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/app_slider.dart';
import 'package:sistrum/widgets/sistrum_chrome.dart';
import 'package:sistrum/widgets/settings_group.dart';

import 'support/app_icon_finder.dart';
import 'support/tooltip_finder.dart';

void main() {
  test(
    'old themes retain outlines and new themes serialize the preference',
    () {
      expect(ThemeSettings.fromJson({}).sistrumGlassOutlines, isTrue);
      const settings = ThemeSettings(sistrumGlassOutlines: false);
      expect(ThemeSettings.fromJson(settings.toJson()), settings);
      expect(
        settings.copyWith(sistrumGlassClarity: 1).sistrumGlassOutlines,
        isFalse,
      );
      expect(settings, isNot(const ThemeSettings()));
    },
  );
  test('glass clarity restores safely from old and invalid settings', () {
    expect(
      ThemeSettings.fromJson({}).sistrumGlassClarity,
      kDefaultSistrumGlassClarity,
    );
    for (final (saved, expected) in [
      (0, 0.0),
      (1, 1.0),
      (-1, 0.0),
      (2, 1.0),
      (double.nan, kDefaultSistrumGlassClarity),
    ]) {
      final settings = ThemeSettings.fromJson({kSistrumGlassClarityKey: saved});
      expect(settings.sistrumGlassClarity, expected);
      expect(ThemeSettings.fromJson(settings.toJson()), settings);
    }
  });
  test('custom accents keep text readable in both appearances', () {
    double contrast(Color first, Color second) {
      final a = first.computeLuminance();
      final b = second.computeLuminance();
      return a > b ? (a + 0.05) / (b + 0.05) : (b + 0.05) / (a + 0.05);
    }

    for (final brightness in Brightness.values) {
      // Grouped settings cells, where tinted action rows sit.
      final cell = brightness == Brightness.dark
          ? const Color(0xff1c1c1e)
          : Colors.white;
      for (final accent in SistrumAccent.values) {
        final scheme = SistrumTheme.build(
          brightness,
          accent: accent,
        ).colorScheme;
        expect(
          contrast(scheme.primary, scheme.surface),
          greaterThanOrEqualTo(4.5),
          reason: '$accent on $brightness',
        );
        expect(
          contrast(scheme.primary, cell),
          greaterThanOrEqualTo(4.5),
          reason: '$accent on a $brightness grouped cell',
        );
        expect(
          contrast(scheme.onPrimary, scheme.primary),
          greaterThanOrEqualTo(4.5),
          reason: 'Button text for $accent on $brightness',
        );
      }
    }
  });

  Future<void> openSettings(
    WidgetTester tester,
    SharedPreferences prefs, {
    bool lowEnd = false,
  }) async {
    tester.view.physicalSize = const Size(390, 1000);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          initialThemeSettingsProvider.overrideWithValue(
            loadBootstrapThemeSettings(prefs),
          ),
          // Low-end Android without forced blur renders flat, opaque glass.
          if (lowEnd) lowEndDeviceProvider.overrideWithValue(true),
        ],
        child: DynamicColorWrapper(
          builder: (light, dark, mode) => MaterialApp(
            theme: light,
            darkTheme: dark,
            themeMode: mode,
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            home: const SistrumSettingsTheme(child: AppearanceSettingsPage()),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
  }

  testWidgets('switching theme style updates the app in place', (tester) async {
    SharedPreferences.setMockInitialValues({});
    final prefs = await SharedPreferences.getInstance();
    final container = ProviderContainer(
      overrides: [
        initialThemeSettingsProvider.overrideWithValue(
          loadBootstrapThemeSettings(prefs),
        ),
      ],
    );
    addTearDown(container.dispose);
    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: DynamicColorWrapper(
          builder: (light, dark, mode) => MaterialApp(
            theme: light,
            home: const Scaffold(body: TextField(key: ValueKey('app-state'))),
          ),
        ),
      ),
    );
    final before = tester.state(find.byKey(const ValueKey('app-state')));

    await container
        .read(themeProvider.notifier)
        .setStyle(AppThemeStyle.sistrum);
    await tester.pumpAndSettle();
    expect(tester.state(find.byKey(const ValueKey('app-state'))), before);

    await container
        .read(themeProvider.notifier)
        .setStyle(AppThemeStyle.material);
    await tester.pumpAndSettle();
    expect(tester.state(find.byKey(const ValueKey('app-state'))), before);
  });

  testWidgets('the Sistrum style preview titles its page as a real page does', (
    tester,
  ) async {
    SharedPreferences.setMockInitialValues({kThemeStyleKey: 'sistrum'});
    final prefs = await SharedPreferences.getInstance();
    await openSettings(tester, prefs);
    TextStyle resolved(Finder text) {
      final widget = tester.widget<Text>(text);
      return DefaultTextStyle.of(
        tester.element(text),
      ).style.merge(widget.style);
    }

    // The page's own large title, and the preview's above its tab bar.
    final page = resolved(find.text('Appearance').first);
    final preview = resolved(find.text('Library').first);
    expect(preview.fontSize, page.fontSize);
    expect(preview.fontWeight, page.fontWeight);
    expect(preview.letterSpacing, page.letterSpacing);
  });

  for (final mode in [ThemeMode.light, ThemeMode.dark]) {
    testWidgets(
      'glass outlines toggle survives restart and local themes ($mode)',
      (tester) async {
        SharedPreferences.setMockInitialValues({
          kThemeStyleKey: 'sistrum',
          kThemeModeKey: mode.name,
        });
        final prefs = await SharedPreferences.getInstance();
        await openSettings(tester, prefs);
        final toggle = find.byKey(const ValueKey('sistrum-glass-outlines'));
        await tester.ensureVisible(toggle);
        await tester.pumpAndSettle();
        await tester.tap(find.text('Glass outlines'));
        await tester.pumpAndSettle();
        expect(prefs.getBool(kSistrumGlassOutlinesKey), isFalse);
        final context = tester.element(toggle);
        expect(SistrumTheme.glassOutlinesOf(context), isFalse);
        final local = SistrumTheme.fromContext(
          context,
          brightness: Brightness.dark,
        );
        expect(local.extension<SistrumTheme>()!.glassOutlines, isFalse);
        expect(
          local.extension<SistrumTheme>()!.glassClarity,
          kDefaultSistrumGlassClarity,
        );
        await tester.pumpWidget(const SizedBox());
        await openSettings(tester, prefs);
        expect(SistrumTheme.glassOutlinesOf(tester.element(toggle)), isFalse);
        await tester.ensureVisible(toggle);
        await tester.pumpAndSettle();
        await tester.tap(find.text('Glass outlines'));
        await tester.pumpAndSettle();
        expect(prefs.getBool(kSistrumGlassOutlinesKey), isTrue);
        final picker = find.byType(SistrumSegmentedControl);
        await tester.scrollUntilVisible(
          picker,
          200,
          scrollable: find.byType(Scrollable).first,
        );
        // The theme picker sits on an opaque group card.
        expect(
          find.descendant(of: picker, matching: find.byType(BackdropFilter)),
          findsNothing,
        );
        expect(tester.takeException(), isNull);
      },
    );

    testWidgets('glass clarity previews live and survives restart ($mode)', (
      tester,
    ) async {
      SharedPreferences.setMockInitialValues({
        kThemeStyleKey: 'sistrum',
        kThemeModeKey: mode.name,
      });
      final prefs = await SharedPreferences.getInstance();
      await openSettings(tester, prefs);
      final slider = find.byKey(const ValueKey('sistrum-glass-clarity'));
      await tester.ensureVisible(slider);
      await tester.pumpAndSettle();
      await tester.drag(slider, const Offset(160, 0));
      await tester.pumpAndSettle();
      expect(tester.widget<AppSlider>(slider).value, 1);
      expect(prefs.getDouble(kSistrumGlassClarityKey), 1);
      final context = tester.element(slider);
      expect(SistrumTheme.glassClarityOf(context), 1);
      expect(
        find.byKey(const ValueKey('sistrum-glass-clear-performance')),
        findsOneWidget,
      );
      expect(
        SistrumTheme.fromContext(
          context,
          brightness: Brightness.dark,
        ).extension<SistrumTheme>()!.glassClarity,
        1,
      );
      await tester.pumpWidget(const SizedBox());
      await openSettings(tester, prefs);
      expect(tester.widget<AppSlider>(slider).value, 1);
      await tester.ensureVisible(slider);
      await tester.pumpAndSettle();
      await tester.drag(slider, const Offset(-320, 0));
      await tester.pumpAndSettle();
      expect(tester.widget<AppSlider>(slider).value, 0);
      expect(prefs.getDouble(kSistrumGlassClarityKey), 0);
      expect(
        find.byKey(const ValueKey('sistrum-glass-clear-performance')),
        findsNothing,
      );
      expect(tester.takeException(), isNull);
    });

    testWidgets('glass clarity waits for blur on flat devices ($mode)', (
      tester,
    ) async {
      SharedPreferences.setMockInitialValues({
        kThemeStyleKey: 'sistrum',
        kThemeModeKey: mode.name,
      });
      final prefs = await SharedPreferences.getInstance();
      await openSettings(tester, prefs, lowEnd: true);
      final slider = find.byKey(const ValueKey('sistrum-glass-clarity'));
      final hint = find.byKey(
        const ValueKey('sistrum-glass-clarity-unavailable'),
      );
      await tester.ensureVisible(slider);
      await tester.pumpAndSettle();
      expect(tester.widget<AppSlider>(slider).onChanged, isNull);
      expect(
        find.byKey(const ValueKey('sistrum-glass-clear-performance')),
        findsNothing,
      );
      expect(
        tester.widget<Text>(hint).data,
        'Glass is opaque on this device. Turn on '
        '“Always use blur effects” to adjust clarity.',
      );
      await tester.drag(slider, const Offset(160, 0));
      await tester.pumpAndSettle();
      expect(
        tester.widget<AppSlider>(slider).value,
        kDefaultSistrumGlassClarity,
      );
      expect(prefs.getDouble(kSistrumGlassClarityKey), isNull);

      final forceBlur = find.text('Always use blur effects');
      await tester.scrollUntilVisible(
        forceBlur,
        200,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      await tester.tap(forceBlur);
      await tester.pumpAndSettle();
      // The lazily built slider scrolled away; bring it back.
      await tester.scrollUntilVisible(
        slider,
        -200,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      expect(hint, findsNothing);
      expect(tester.widget<AppSlider>(slider).onChanged, isNotNull);
      await tester.drag(slider, const Offset(160, 0));
      await tester.pumpAndSettle();
      expect(prefs.getDouble(kSistrumGlassClarityKey), 1);
      expect(tester.takeException(), isNull);
    });

    testWidgets('glass clarity can override system contrast ($mode)', (
      tester,
    ) async {
      tester.platformDispatcher.accessibilityFeaturesTestValue =
          const FakeAccessibilityFeatures(highContrast: true);
      addTearDown(
        tester.platformDispatcher.clearAccessibilityFeaturesTestValue,
      );
      SharedPreferences.setMockInitialValues({
        kThemeStyleKey: 'sistrum',
        kThemeModeKey: mode.name,
      });
      final prefs = await SharedPreferences.getInstance();
      await openSettings(tester, prefs);
      final slider = find.byKey(const ValueKey('sistrum-glass-clarity'));
      await tester.ensureVisible(slider);
      await tester.pumpAndSettle();
      expect(tester.widget<AppSlider>(slider).onChanged, isNull);
      expect(
        tester
            .widget<Text>(
              find.byKey(const ValueKey('sistrum-glass-clarity-unavailable')),
            )
            .data,
        'Your system requests increased contrast, so glass stays opaque. '
        'Turn on “Always use blur effects” to use glass anyway; '
        'text contrast is preserved.',
      );
      final forceBlur = find.text('Always use blur effects');
      await tester.scrollUntilVisible(
        forceBlur,
        200,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      await tester.tap(forceBlur);
      await tester.pumpAndSettle();
      await tester.scrollUntilVisible(
        slider,
        -200,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      expect(tester.widget<AppSlider>(slider).onChanged, isNotNull);
      expect(
        find.byKey(const ValueKey('sistrum-glass-clarity-unavailable')),
        findsNothing,
      );
      expect(MediaQuery.highContrastOf(tester.element(slider)), isTrue);
      expect(find.byType(BackdropFilter), findsWidgets);
      await tester.drag(slider, const Offset(160, 0));
      await tester.pumpAndSettle();
      expect(prefs.getDouble(kSistrumGlassClarityKey), 1);

      await tester.pumpWidget(const SizedBox());
      await openSettings(tester, prefs);
      await tester.ensureVisible(slider);
      await tester.pumpAndSettle();
      expect(tester.widget<AppSlider>(slider).onChanged, isNotNull);
      expect(tester.widget<AppSlider>(slider).value, 1);
      expect(tester.takeException(), isNull);
    });

    testWidgets('Sistrum accent updates live and survives restart ($mode)', (
      tester,
    ) async {
      SharedPreferences.setMockInitialValues({
        kThemeStyleKey: 'sistrum',
        kThemeModeKey: mode.name,
        kSeedColorKey: 0xff123456,
        kSistrumAccentKey: 'red',
        kSistrumAccentMovedToBlueKey: true,
      });
      final prefs = await SharedPreferences.getInstance();
      await openSettings(tester, prefs);
      final page = find.byType(AppearanceSettingsPage);
      final initial = Theme.of(tester.element(page));
      expect(
        initial.colorScheme.primary,
        SistrumTheme.accentColor(SistrumAccent.red, initial.brightness),
      );

      final blue = findByTooltip('Blue');
      await tester.ensureVisible(blue);
      await tester.tap(blue);
      await tester.pumpAndSettle();
      final theme = Theme.of(tester.element(page));
      expect(
        theme.colorScheme.primary,
        SistrumTheme.accentColor(SistrumAccent.blue, theme.brightness),
      );
      expect(prefs.getString(kSistrumAccentKey), 'blue');
      expect(prefs.getInt(kSeedColorKey), 0xff123456);
      final overlay = SistrumTheme.fromContext(
        tester.element(page),
        brightness: Brightness.dark,
      );
      expect(overlay.extension<SistrumTheme>()!.accent, SistrumAccent.blue);
      expect(
        overlay.colorScheme.primary,
        SistrumTheme.accentColor(SistrumAccent.blue, Brightness.dark),
      );

      await tester.pumpWidget(const SizedBox());
      await openSettings(tester, prefs);
      expect(
        Theme.of(tester.element(page)).colorScheme.primary,
        theme.colorScheme.primary,
      );
      await tester.ensureVisible(findByTooltip('Red (default)'));
      await tester.tap(findByTooltip('Red (default)'));
      await tester.pumpAndSettle();
      expect(
        Theme.of(tester.element(page)).colorScheme.primary,
        initial.colorScheme.primary,
      );
      expect(tester.takeException(), isNull);
    });
  }

  testWidgets('the Sistrum preview shows the tabs the Sistrum bar has', (
    tester,
  ) async {
    SharedPreferences.setMockInitialValues({kThemeStyleKey: 'sistrum'});
    final prefs = await SharedPreferences.getInstance();
    await openSettings(tester, prefs);
    final bar = find.byType(SistrumTabBar);
    expect(bar, findsOneWidget);
    Finder inBar(String label) =>
        find.descendant(of: bar, matching: find.text(label));
    expect(inBar('Home'), findsWidgets);
    expect(inBar('Library'), findsWidgets);
    expect(inBar('Search'), findsWidgets);
    expect(inBar('Settings'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('Sistrum accent swatches share one row on a phone', (
    tester,
  ) async {
    SharedPreferences.setMockInitialValues({kThemeStyleKey: 'sistrum'});
    final prefs = await SharedPreferences.getInstance();
    await openSettings(tester, prefs);
    final first = findByTooltip('Red (default)');
    await tester.ensureVisible(first);
    await tester.pumpAndSettle();
    final swatches = find.descendant(
      of: find.ancestor(of: first, matching: find.byType(Row)).first,
      matching: find.byType(IconButton),
    );
    expect(swatches, findsNWidgets(SistrumAccent.values.length));
    final top = tester.getTopLeft(first).dy;
    for (final swatch in swatches.evaluate()) {
      final box = swatch.renderObject! as RenderBox;
      expect(box.localToGlobal(Offset.zero).dy, top);
      expect(box.size.width, inInclusiveRange(36, 48));
      expect(box.size.height, box.size.width);
    }
    expect(tester.takeException(), isNull);
  });

  for (final style in AppThemeStyle.values) {
    testWidgets('Custom font and App Language line up with their '
        'neighbours ($style)', (tester) async {
      SharedPreferences.setMockInitialValues({kThemeStyleKey: style.name});
      final prefs = await SharedPreferences.getInstance();
      await openSettings(tester, prefs);
      Future<double> left(String title) async {
        final text = find.text(title);
        await tester.scrollUntilVisible(
          text,
          200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        return tester.getTopLeft(text).dx;
      }

      final styleRow = await left('Material');
      // A style is chosen in place: one check, and no arrow on the other.
      for (final name in ['Material', 'Sistrum']) {
        final row = find.ancestor(
          of: find.text(name),
          matching: find.byType(SettingsItem),
        );
        expect(
          find.descendant(of: row, matching: find.byType(SettingsChoiceMark)),
          findsOneWidget,
        );
        for (final arrow in [Icons.chevron_right, CupertinoIcons.forward]) {
          expect(
            find.descendant(of: row, matching: findAppIcon(arrow)),
            findsNothing,
          );
        }
      }
      final neighbour = await left('Use system font');
      expect(styleRow, neighbour);
      expect(await left('Custom font'), neighbour);
      expect(await left('App Language'), neighbour);
      if (style == AppThemeStyle.sistrum) {
        // History View is a row title over the same control as the theme.
        expect(await left('History View'), neighbour);
        final block = find.ancestor(
          of: find.text('History View'),
          matching: find.byType(SettingsSearchTarget),
        );
        expect(
          find.descendant(
            of: block,
            matching: find.byType(SistrumSegmentedControl),
          ),
          findsOneWidget,
        );
        await tester.tap(find.text('List'));
        await tester.pumpAndSettle();
        expect(prefs.getString('app_settings'), contains('"list"'));
      }
      expect(tester.takeException(), isNull);
    });
  }

  for (final style in AppThemeStyle.values) {
    testWidgets('system font persists and restores the default ($style)', (
      tester,
    ) async {
      SharedPreferences.setMockInitialValues({
        kThemeStyleKey: style.name,
        kSistrumAccentKey: 'blue',
        kUseDynamicColorKey: false,
      });
      final prefs = await SharedPreferences.getInstance();
      await openSettings(tester, prefs);
      final page = find.byType(AppearanceSettingsPage);
      final original = Theme.of(
        tester.element(page),
      ).textTheme.bodyLarge!.fontFamily;
      final setting = find.text('Use system font');
      await tester.scrollUntilVisible(
        setting,
        200,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      await tester.tap(setting);
      await tester.pumpAndSettle();
      final theme = Theme.of(tester.element(page));
      final systemFamily = theme.textTheme.bodyLarge!.fontFamily;
      expect(systemFamily, isNot('Inter'));
      expect(systemFamily, isNot('Google Sans Flex'));
      expect(prefs.getBool(kUseSystemFontKey), isTrue);
      if (style == AppThemeStyle.sistrum) {
        final overlay = SistrumTheme.fromContext(
          tester.element(page),
          brightness: Brightness.dark,
        );
        expect(overlay.extension<SistrumTheme>()!.useSystemFont, isTrue);
        expect(overlay.extension<SistrumTheme>()!.accent, SistrumAccent.blue);
        expect(overlay.textTheme.bodyLarge!.fontFamily, systemFamily);
      }
      await tester.pumpWidget(const SizedBox());
      await openSettings(tester, prefs);
      expect(
        Theme.of(tester.element(page)).textTheme.bodyLarge!.fontFamily,
        systemFamily,
      );
      await tester.scrollUntilVisible(
        setting,
        200,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.pumpAndSettle();
      await tester.tap(setting);
      await tester.pumpAndSettle();
      expect(prefs.getBool(kUseSystemFontKey), isFalse);
      expect(
        Theme.of(tester.element(page)).textTheme.bodyLarge!.fontFamily,
        original,
      );
      expect(tester.takeException(), isNull);
    });
  }
}
