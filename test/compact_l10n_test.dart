import 'dart:ui';

import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/l10n/app_localizations.dart';
import 'package:mornye/l10n/app_localizations_en.dart';
import 'package:mornye/l10n/supported_locales.dart';

void main() {
  test('generated supportedLocales matches filteredSupportedLocales', () {
    expect(
      AppLocalizations.supportedLocales.toSet(),
      equals(filteredSupportedLocales.toSet()),
    );
    expect(AppLocalizations.supportedLocales, hasLength(3));
  });

  test('all active locales and language fallbacks resolve and inherit en', () {
    final en = lookupAppLocalizations(const Locale('en'));
    for (final locale in filteredSupportedLocales) {
      final l10n = lookupAppLocalizations(locale);
      expect(l10n, isA<AppLocalizationsEn>(), reason: '$locale');
      expect(l10n.settingsTitle, isNotEmpty, reason: '$locale');
      expect(
        l10n.libraryLyricsSearchDescription,
        isNotEmpty,
        reason: '$locale',
      );
      expect(l10n.libraryLyricsIndexing(3), isNotEmpty, reason: '$locale');
    }

    for (final removed in const [
      Locale('de'),
      Locale('es', 'ES'),
      Locale('zh'),
    ]) {
      final resolved = resolveSupportedLocale(
        removed,
        filteredSupportedLocales,
      );
      expect(resolved, const Locale('en'), reason: '$removed');
      expect(
        lookupAppLocalizations(resolved),
        isA<AppLocalizationsEn>(),
        reason: '$removed',
      );
    }

    // Spot-check values present in each target ARB, and the English fallback
    // for a key missing from both target ARB files.
    final ar = lookupAppLocalizations(const Locale('ar'));
    expect(ar.settingsTitle, 'الإعدادات');
    final fr = lookupAppLocalizations(const Locale('fr'));
    expect(fr.settingsTitle, 'Paramètres');
    expect(ar.appearanceInterfaceSize, en.appearanceInterfaceSize);
    expect(fr.appearanceInterfaceSize, en.appearanceInterfaceSize);
    const missingFallback =
        'Search lyrics saved in your songs. The first search may take a while; '
        'you can switch filters to stop it.';
    expect(en.settingsTitle, 'Settings');
    expect(en.libraryLyricsSearchDescription, missingFallback);
    expect(
      ar.libraryLyricsSearchDescription,
      en.libraryLyricsSearchDescription,
    );
    expect(
      fr.libraryLyricsSearchDescription,
      en.libraryLyricsSearchDescription,
    );
  });

  test('regional matching is preserved with a synthetic supported list', () {
    const supported = [Locale('en'), Locale('fr', 'CA'), Locale('ar', 'EG')];
    expect(
      resolveSupportedLocale(const Locale('fr', 'CA'), supported),
      const Locale('fr', 'CA'),
    );
    expect(
      resolveSupportedLocale(const Locale('fr', 'FR'), supported),
      const Locale('fr', 'CA'),
    );
    expect(
      resolveSupportedLocale(const Locale('ar', 'SA'), supported),
      const Locale('ar', 'EG'),
    );
    expect(
      resolveSupportedLocale(const Locale('de', 'DE'), supported),
      const Locale('en'),
    );
    expect(resolveSupportedLocale(null, supported), const Locale('en'));
  });
}
