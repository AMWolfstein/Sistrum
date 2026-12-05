import 'dart:io';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_riverpod/misc.dart' show Override;
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/models/library_database_models.dart';
import 'package:mornye/models/settings.dart';
import 'package:mornye/models/unified_library_item.dart';
import 'package:mornye/providers/download_history_provider.dart';
import 'package:mornye/providers/library_artist_songs_provider.dart';
import 'package:mornye/providers/library_browse_provider.dart';
import 'package:mornye/providers/library_collections_provider.dart';
import 'package:mornye/providers/music_player_provider.dart';
import 'package:mornye/providers/settings_provider.dart';
import 'package:mornye/screens/library_mix_screen.dart';
import 'package:mornye/screens/mornye_library_screen.dart';
import 'package:mornye/services/playable_media.dart' show PlayableMedia;
import 'package:mornye/theme/app_theme.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/app_sliver_header.dart';
import 'package:mornye/widgets/desktop/artist_album_sections.dart';
import 'package:mornye/widgets/desktop/desktop_selection.dart';

import 'package:shared_preferences/shared_preferences.dart';

import 'support/fixed_settings.dart';

class _History extends DownloadHistoryNotifier {
  @override
  DownloadHistoryState build() => DownloadHistoryState();
}

class _Collections extends LibraryCollectionsNotifier {
  @override
  LibraryCollectionsState build() => LibraryCollectionsState(isLoaded: true);
}

class _Player implements MusicPlayerController {
  final queues = <(List<String>, int)>[];

  @override
  Future<void> playAll(
    List<PlayableMedia> items, {
    int initialIndex = 0,
    Duration? initialPosition,
  }) async =>
      queues.add(([for (final media in items) media.source], initialIndex));

  @override
  Future<void> setShuffle(bool enabled) async {}

  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

UnifiedLibraryItem _song(
  String title, {
  required String artist,
  required String album,
  required int track,
  String? albumArtist,
}) {
  final path = '${_music.path}/$title.flac';
  File(path)
    ..createSync(recursive: true)
    ..writeAsBytesSync(const [0]);
  return UnifiedLibraryItem.fromLocalLibrary(
    LocalLibraryItem(
      id: title,
      trackName: title,
      artistName: artist,
      albumName: album,
      albumArtist: albumArtist,
      filePath: path,
      trackNumber: track,
      discNumber: 1,
      duration: 200,
      releaseDate: '2020',
      genre: 'Pop',
      scannedAt: DateTime(2026, 11, 30),
    ),
  );
}

final _music = Directory.systemTemp.createTempSync('all-artists-ui');

final _songs = [
  _song('Light', artist: 'Bea', album: 'Bright', track: 1),
  _song('Glow', artist: 'Bea', album: 'Bright', track: 2),
  _song('Rain', artist: 'Ana', album: 'Grey', track: 1),
  // A guest credit stays under the album's artist.
  _song(
    'Duet',
    artist: 'Ana, Bea',
    album: 'Grey',
    track: 2,
    albumArtist: 'Ana',
  ),
];

LibraryBrowseEntry _artist(String name) => LibraryBrowseEntry(
  source: 'local',
  key: name.toLowerCase(),
  name: name,
  artist: name,
  samplePath: '',
  trackCount: 2,
);

List<Override> _overrides(_Player player, {List<UnifiedLibraryItem>? songs}) =>
    [
      settingsProvider.overrideWith(
        () => FixedSettingsNotifier(
          const AppSettings(
            listeningStatisticsEnabled: false,
            libraryAlbumSortMode: 'a-z',
          ),
        ),
      ),
      downloadHistoryProvider.overrideWith(_History.new),
      libraryCollectionsProvider.overrideWith(_Collections.new),
      libraryBrowsePageLoaderProvider.overrideWithValue(
        (request) async => LibraryBrowsePage([_artist('Ana'), _artist('Bea')]),
      ),
      libraryAllSongsProvider.overrideWith((ref) async => songs ?? _songs),
      libraryArtistSongsProvider.overrideWith(
        (ref, artist) async => [
          for (final song in _songs)
            if (song.artistName.contains(artist)) song,
        ],
      ),
      currentMediaItemProvider.overrideWithBuild(
        (ref, notifier) => const Stream.empty(),
      ),
      playbackPlayingProvider.overrideWith((ref) => false),
      musicPlayerControllerProvider.overrideWithValue(player),
    ];

Widget _app(List<Override> overrides, Widget body, {bool mornye = true}) =>
    ProviderScope(
      overrides: overrides,
      child: MaterialApp(
        theme: mornye ? MornyeTheme.build(Brightness.dark) : AppTheme.dark(),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: Scaffold(body: body),
      ),
    );

/// The All Artists page in a 1400 x 887 window, beside a 508 pt list and
/// its 1 pt border.
Future<_Player> _pumpPage(
  WidgetTester tester, {
  List<UnifiedLibraryItem>? songs,
}) async {
  tester.view.physicalSize = const Size(1400, 887);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  final player = _Player();
  await tester.pumpWidget(
    _app(
      _overrides(player, songs: songs),
      const Row(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          SizedBox(width: 509),
          Expanded(
            child: SidebarRootPage(child: LibraryMixScreen.allArtists()),
          ),
        ],
      ),
    ),
  );
  await _settle(tester);
  return player;
}

Future<void> _settle(WidgetTester tester) async {
  for (var i = 0; i < 12; i++) {
    await tester.pump(const Duration(milliseconds: 100));
  }
}

void main() {
  setUp(() => SharedPreferences.setMockInitialValues({}));
  tearDownAll(() => _music.deleteSync(recursive: true));
  setUp(() {
    DesktopDoubleClick.reset();
  });

  test('songs group under their album artist, A to Z', () {
    final groups = artistAlbumGroups(_songs, sort: 'a-z');
    expect([for (final group in groups) group.name], ['Ana', 'Bea']);
    expect(
      [for (final song in groups.first.items) song.trackName],
      ['Rain', 'Duet'],
    );
    expect(
      [for (final song in groups.last.items) song.trackName],
      ['Light', 'Glow'],
    );
  });

  testWidgets('a long Library builds its albums as they scroll near', (
    tester,
  ) async {
    await _pumpPage(
      tester,
      songs: [
        for (var i = 10; i < 70; i++)
          _song('Song $i', artist: 'Artist $i', album: 'Album $i', track: 1),
      ],
    );
    expect(find.byType(LibraryBrowseArtwork).evaluate().length, lessThan(6));
    expect(find.text('Artist 40'), findsNothing);

    await tester.scrollUntilVisible(
      find.text('Artist 40'),
      500,
      scrollable: find.byType(Scrollable).first,
    );
    expect(find.text('Artist 40'), findsOneWidget);
    expect(find.byType(LibraryBrowseArtwork).evaluate().length, lessThan(30));
    expect(tester.takeException(), isNull);
  });
}
