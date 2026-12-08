import 'dart:ui';

import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/l10n/app_localizations.dart';

void main() {
  test('plural one forms show their own count, not a hardcoded 1', () {
    final ru = lookupAppLocalizations(const Locale('ru'));
    expect(ru.albumFooterLength(21, 1), '21 песня, 1 минута');
    expect(ru.podcastSelectionDownloadStarted(21), 'Загрузка 21 эпизода');
    expect(
      ru.podcastSelectionRemoveDownloadMessage(21),
      'Удалить скачанный файл 21 эпизода?',
    );

    final uk = lookupAppLocalizations(const Locale('uk'));
    expect(uk.albumFooterLength(21, 1), '21 пісня, 1 хвилина');
    expect(uk.podcastSelectionDownloadStarted(21), 'Завантаження 21 епізоду');
    expect(
      uk.podcastSelectionRemoveDownloadMessage(21),
      'Видалити завантажений файл 21 епізоду?',
    );

    // French's one category covers zero as well.
    final fr = lookupAppLocalizations(const Locale('fr'));
    expect(fr.albumFooterLength(0, 0), '0 titre, 0 minute');
    expect(
      fr.podcastSelectionDownloadStarted(0),
      'Téléchargement de 0 épisode',
    );
    expect(
      fr.podcastSelectionRemoveDownloadMessage(0),
      'Supprimer le fichier téléchargé de 0 épisode ?',
    );
    expect(fr.backupArtistPicturesTooMany(0), contains('0 image'));

    // Portuguese Portugal keeps 0 in other, and must still show its number.
    final pt = lookupAppLocalizations(const Locale('pt', 'PT'));
    expect(pt.albumFooterLength(0, 0), '0 faixas, 0 minutos');
    expect(pt.albumFooterLength(21, 1), '21 faixas, 1 minuto');
  });
}
