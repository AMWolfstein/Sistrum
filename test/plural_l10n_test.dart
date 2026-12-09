import 'dart:ui';

import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/l10n/app_localizations.dart';

void main() {
  test('plural forms keep the current count', () {
    for (final locale in const [Locale('ar'), Locale('fr')]) {
      final l10n = lookupAppLocalizations(locale);
      expect(l10n.albumFooterLength(21, 1), contains('21'), reason: '$locale');
      expect(
        l10n.podcastSelectionDownloadStarted(21),
        contains('21'),
        reason: '$locale',
      );
      expect(
        l10n.podcastSelectionRemoveDownloadMessage(21),
        contains('21'),
        reason: '$locale',
      );
      expect(
        l10n.backupArtistPicturesTooMany(21),
        contains('21'),
        reason: '$locale',
      );
    }
  });
}
