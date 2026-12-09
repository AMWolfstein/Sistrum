// Locales shipped with Sistrum. English is the source; Arabic and French are
// maintained in-tree.

import 'dart:ui' show PlatformDispatcher;

import 'package:flutter/widgets.dart';
import 'package:sistrum/l10n/app_localizations.dart';

/// List of locales that meet the translation threshold.
/// Only these languages will be available in the app.
const List<Locale> filteredSupportedLocales = <Locale>[
  Locale('en'),
  Locale('ar'),
  Locale('fr'),
];

/// Set of locale codes for quick lookup.
const Set<String> filteredLocaleCodes = <String>{'en', 'ar', 'fr'};

/// The locale the language setting names, or null to follow the device.
Locale? localeFromSetting(String setting) {
  if (setting == 'system' || setting.isEmpty) return null;
  final parts = setting.split('_');
  return parts.length == 2 ? Locale(parts[0], parts[1]) : Locale(parts[0]);
}

Locale _fallbackLocale(Iterable<Locale> supportedLocales) {
  for (final supportedLocale in supportedLocales) {
    if (supportedLocale.languageCode == 'en') {
      return supportedLocale;
    }
  }
  return supportedLocales.first;
}

/// The supported locale closest to [requestedLocale]: the same language and
/// region, then the same language, then English.
Locale resolveSupportedLocale(
  Locale? requestedLocale,
  Iterable<Locale> supportedLocales,
) {
  if (requestedLocale == null) {
    return _fallbackLocale(supportedLocales);
  }

  for (final supportedLocale in supportedLocales) {
    if (supportedLocale.languageCode == requestedLocale.languageCode &&
        supportedLocale.countryCode == requestedLocale.countryCode) {
      return supportedLocale;
    }
  }

  for (final supportedLocale in supportedLocales) {
    if (supportedLocale.languageCode == requestedLocale.languageCode) {
      return supportedLocale;
    }
  }

  return _fallbackLocale(supportedLocales);
}

/// The app's strings outside the widget tree, such as for the media browser
/// a car opens while the app is closed, in the language [setting] names.
AppLocalizations appLocalizationsFor(String setting) => lookupAppLocalizations(
  resolveSupportedLocale(
    localeFromSetting(setting) ?? PlatformDispatcher.instance.locale,
    filteredSupportedLocales,
  ),
);
