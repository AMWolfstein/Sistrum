import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/l10n/app_localizations.dart';

void main() {
  group('setup and tutorial copy', () {
    test('uses the current app name and extension-based workflow', () {
      for (final locale in AppLocalizations.supportedLocales) {
        final strings = lookupAppLocalizations(locale);
        final setupTagline = strings.setupDownloadInFlac.toLowerCase();
        final firstTip = strings.tutorialWelcomeTip1.toLowerCase();

        expect(
          strings.tutorialWelcomeTitle,
          contains('Sistrum'),
          reason: 'Unexpected app name for $locale',
        );
        expect(strings.appName, 'Sistrum', reason: 'App name for $locale');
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
  });
}
