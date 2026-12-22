import 'dart:convert';

import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:mornye/constants/language_choices.dart';
import 'package:mornye/l10n/app_localizations_en.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/l10n/supported_locales.dart';
import 'package:mornye/models/theme_settings.dart';
import 'package:mornye/providers/settings_provider.dart';
import 'package:mornye/providers/theme_provider.dart';
import 'package:mornye/screens/settings/appearance_settings_page.dart';
import 'package:mornye/theme/dynamic_color_wrapper.dart';
import 'package:mornye/widgets/settings_group.dart';

import 'support/app_icon_finder.dart';

void main() {
  const supportedLocales = [Locale('en'), Locale('ar'), Locale('fr')];
  const removedLocales = [
    Locale('de'),
    Locale('es'),
    Locale('es', 'ES'),
    Locale('hi'),
    Locale('id'),
    Locale('it'),
    Locale('ja'),
    Locale('ko'),
    Locale('nl'),
    Locale('pt'),
    Locale('pt', 'PT'),
    Locale('ru'),
    Locale('tr'),
    Locale('uk'),
    Locale('vi'),
    Locale('zh'),
    Locale('zh', 'CN'),
    Locale('zh', 'TW'),
  ];
  const removedSettings = [
    'de',
    'es',
    'es_ES',
    'hi',
    'id',
    'it',
    'ja',
    'ko',
    'nl',
    'pt',
    'pt_PT',
    'ru',
    'tr',
    'uk',
    'vi',
    'zh',
    'zh_CN',
    'zh_TW',
  ];

  test('the app offers exactly English, Arabic and French', () {
    expect(filteredSupportedLocales.toSet(), supportedLocales.toSet());
    expect(filteredSupportedLocales, hasLength(3));
    expect(filteredLocaleCodes, {'en', 'ar', 'fr'});
    expect(supportedLanguageChoices.map((choice) => choice.$1).toList(), [
      'system',
      'en',
      'ar',
      'fr',
    ]);
    expect(AppLocalizations.supportedLocales.toSet(), supportedLocales.toSet());
  });

  test('each removed system language resolves to English', () {
    for (final locale in removedLocales) {
      expect(
        resolveSupportedLocale(locale, filteredSupportedLocales),
        const Locale('en'),
        reason: '$locale',
      );
    }
  });

  test('each removed saved language resolves to English', () {
    for (final setting in removedSettings) {
      expect(
        resolveSupportedLocale(
          localeFromSetting(setting),
          filteredSupportedLocales,
        ),
        const Locale('en'),
        reason: setting,
      );
      final l10n = appLocalizationsFor(setting);
      expect(l10n, isA<AppLocalizationsEn>(), reason: setting);
      expect(l10n.settingsTitle, 'Settings', reason: setting);
    }
  });

  test('a manual English, Arabic or French choice is respected', () {
    for (final (setting, locale, title) in [
      ('en', const Locale('en'), 'Settings'),
      ('ar', const Locale('ar'), 'الإعدادات'),
      ('fr', const Locale('fr'), 'Paramètres'),
    ]) {
      expect(
        resolveSupportedLocale(
          localeFromSetting(setting),
          filteredSupportedLocales,
        ),
        locale,
      );
      final l10n = appLocalizationsFor(setting);
      expect(l10n.localeName, setting);
      expect(l10n.settingsTitle, title);
    }
  });

  Future<SharedPreferences> pumpAppearance(
    WidgetTester tester,
    String savedLocale,
  ) async {
    SharedPreferences.setMockInitialValues({
      kThemeStyleKey: AppThemeStyle.material.name,
      'app_settings': jsonEncode({'locale': savedLocale}),
    });
    final prefs = await SharedPreferences.getInstance();
    tester.view.physicalSize = const Size(390, 1000);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          initialSettingsProvider.overrideWithValue(
            loadBootstrapSettings(prefs),
          ),
          initialThemeSettingsProvider.overrideWithValue(
            loadBootstrapThemeSettings(prefs),
          ),
        ],
        child: DynamicColorWrapper(
          builder: (light, dark, mode) => MaterialApp(
            theme: light,
            darkTheme: dark,
            themeMode: mode,
            localizationsDelegates: appLocalizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            home: const AppearanceSettingsPage(),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(
      find.text('App Language'),
      200,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.pumpAndSettle();
    return prefs;
  }

  Future<void> openLanguageSheet(WidgetTester tester) async {
    await tester.tap(find.text('App Language'));
    await tester.pumpAndSettle();
  }

  ListTile optionTile(WidgetTester tester, String label) {
    final finder = find.widgetWithText(ListTile, label);
    expect(finder, findsOneWidget, reason: label);
    return tester.widget<ListTile>(finder);
  }

  Finder optionCheck(String label) => find.descendant(
    of: find.widgetWithText(ListTile, label),
    matching: findAppIcon(Icons.check),
  );

  testWidgets('a removed saved language shows and selects English', (
    tester,
  ) async {
    final prefs = await pumpAppearance(tester, 'de');
    final languageRow = find.ancestor(
      of: find.text('App Language'),
      matching: find.byType(SettingsItem),
    );
    expect(languageRow, findsOneWidget);
    expect(
      find.descendant(of: languageRow, matching: find.text('English')),
      findsOneWidget,
    );
    expect(
      find.descendant(of: languageRow, matching: find.text('de')),
      findsNothing,
    );

    await openLanguageSheet(tester);
    expect(optionTile(tester, 'English').selected, isTrue);
    expect(optionCheck('English'), findsOneWidget);
    for (final label in ['System Default', 'العربية', 'Français']) {
      expect(optionTile(tester, label).selected, isFalse, reason: label);
      expect(optionCheck(label), findsNothing, reason: label);
    }

    await tester.tap(find.widgetWithText(ListTile, 'English'));
    await tester.pumpAndSettle();
    expect(find.byType(ListTile), findsNothing);
    final saved = jsonDecode(prefs.getString('app_settings')!) as Map;
    expect(saved['locale'], 'en');
  });

  for (final (saved, label) in [
    ('system', 'System Default'),
    ('en', 'English'),
    ('ar', 'العربية'),
    ('fr', 'Français'),
  ]) {
    testWidgets('saved $saved keeps its own Settings language selection', (
      tester,
    ) async {
      await pumpAppearance(tester, saved);
      final languageRow = find.ancestor(
        of: find.text('App Language'),
        matching: find.byType(SettingsItem),
      );
      expect(languageRow, findsOneWidget);
      expect(
        find.descendant(of: languageRow, matching: find.text(label)),
        findsOneWidget,
      );

      await openLanguageSheet(tester);
      for (final option in [
        'System Default',
        'English',
        'العربية',
        'Français',
      ]) {
        final selected = option == label;
        expect(optionTile(tester, option).selected, selected, reason: option);
        expect(
          optionCheck(option),
          selected ? findsOneWidget : findsNothing,
          reason: option,
        );
      }
    });
  }
}
