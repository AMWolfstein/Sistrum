import 'dart:ui';

import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/l10n/app_localizations.dart';
import 'package:sistrum/l10n/app_localizations_en.dart';
import 'package:sistrum/l10n/supported_locales.dart';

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
    final ar = lookupAppLocalizations(const Locale('ar'));
    expect(ar.settingsTitle, isNot(en.settingsTitle));
    final fr = lookupAppLocalizations(const Locale('fr'));
    expect(fr.settingsTitle, isNot(en.settingsTitle));
  });
}
