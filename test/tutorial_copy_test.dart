import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/l10n/app_localizations.dart';

void main() {
  group('setup and tutorial copy', () {
    test('uses the current app name and extension-based workflow', () {
      for (final locale in AppLocalizations.supportedLocales) {
        final strings = lookupAppLocalizations(locale);
        final setupTagline = strings.setupDownloadInFlac.toLowerCase();
        final firstTip = strings.tutorialWelcomeTip1.toLowerCase();

        expect(
          strings.tutorialWelcomeTitle,
          contains('Mornye'),
          reason: 'Unexpected app name for $locale',
        );
        expect(strings.appName, 'Mornye', reason: 'App name for $locale');
        expect(
          setupTagline,
          isNot(contains('spotify')),
          reason: 'Provider-specific setup tagline for $locale',
        );
        expect(
          firstTip,
          isNot(anyOf(contains('spotify'), contains('deezer'))),
          reason: 'Provider-specific tutorial tip for $locale',
        );
      }
    });

    test('English and French describe the current feature set', () {
      final english = lookupAppLocalizations(const Locale('en'));
      final french = lookupAppLocalizations(const Locale('fr'));

      expect(english.tutorialWelcomeDesc, contains('extensions'));
      expect(english.tutorialLibraryTip2, contains('built-in player'));
      expect(french.tutorialWelcomeDesc, contains('extensions'));
      expect(french.tutorialWelcomeDesc, isNot(english.tutorialWelcomeDesc));
      expect(french.tutorialLibraryTip2, contains('lecteur intégré'));
      expect(french.tutorialLibraryTip2, isNot(english.tutorialLibraryTip2));
    });
  });
}
