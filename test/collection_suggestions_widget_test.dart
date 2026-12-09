import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/models/track.dart';
import 'package:sistrum/providers/collection_suggestions_provider.dart';
import 'package:sistrum/providers/library_collections_provider.dart';
import 'package:sistrum/providers/music_player_provider.dart';
import 'package:sistrum/providers/settings_provider.dart';
import 'package:sistrum/services/collection_suggestions.dart';
import 'package:sistrum/theme/app_theme.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/collection_suggestions_section.dart';
import 'package:sistrum/widgets/sistrum_chrome.dart';

import 'support/fixed_settings.dart';
import 'support/tooltip_finder.dart';

const _fresh = Track(
  id: 'fresh',
  name: 'Fresh song',
  artistName: 'Fresh artist',
  albumName: 'Album',
  duration: 180,
);

class _Collections extends LibraryCollectionsNotifier {
  @override
  LibraryCollectionsState build() => LibraryCollectionsState(isLoaded: true);

  void publish(List<Track> tracks) {
    final date = DateTime.utc(2026);
    state = state.copyWith(
      playlists: [
        UserPlaylistCollection(
          id: 'example-playlist',
          name: 'Example playlist',
          createdAt: date,
          updatedAt: date,
          tracks: [
            for (final track in tracks)
              CollectionTrackEntry(key: track.id, track: track, addedAt: date),
          ],
        ),
      ],
    );
  }
}

Widget _app(
  ProviderContainer container,
  Widget child, {
  required bool sistrum,
}) => UncontrolledProviderScope(
  container: container,
  child: MaterialApp(
    theme: sistrum ? SistrumTheme.build(Brightness.light) : AppTheme.light(),
    localizationsDelegates: AppLocalizations.localizationsDelegates,
    supportedLocales: AppLocalizations.supportedLocales,
    home: Scaffold(body: child),
  ),
);

void main() {
  testWidgets('playlist membership updates filter already loaded suggestions', (
    tester,
  ) async {
    final collections = _Collections();
    final container = ProviderContainer(
      overrides: [
        settingsProvider.overrideWith(FixedSettingsNotifier.new),
        libraryCollectionsProvider.overrideWith(() => collections),
        currentMediaItemProvider.overrideWithBuild(
          (ref, notifier) => Stream.value(null),
        ),
        collectionSuggestionsProvider.overrideWith(
          (ref, request) async =>
              const CollectionSuggestions(tracks: [_fresh], related: true),
        ),
      ],
    );
    addTearDown(container.dispose);
    await tester.pumpWidget(
      _app(
        container,
        const CustomScrollView(
          slivers: [
            CollectionSuggestionsSliver(
              collectionKey: 'playlist:example-playlist',
              tracks: [],
              playlistId: 'example-playlist',
            ),
          ],
        ),
        sistrum: false,
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('Fresh song'), findsOneWidget);
    collections.publish([_fresh]);
    await tester.pumpAndSettle();
    expect(find.text('Fresh song'), findsNothing);
    collections.publish([]);
    await tester.pumpAndSettle();
    expect(find.text('Fresh song'), findsOneWidget);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('adding a suggestion answers in the Sistrum message style', (
    tester,
  ) async {
    final collections = _KeptCollections();
    final container = ProviderContainer(
      overrides: [
        settingsProvider.overrideWith(FixedSettingsNotifier.new),
        libraryCollectionsProvider.overrideWith(() => collections),
        currentMediaItemProvider.overrideWithBuild(
          (ref, notifier) => Stream.value(null),
        ),
        collectionSuggestionsProvider.overrideWith(
          (ref, request) async =>
              const CollectionSuggestions(tracks: [_fresh], related: true),
        ),
      ],
    );
    addTearDown(container.dispose);
    await tester.pumpWidget(
      _app(
        container,
        const CustomScrollView(
          slivers: [
            CollectionSuggestionsSliver(
              collectionKey: 'playlist:example-playlist',
              tracks: [],
              playlistId: 'example-playlist',
            ),
          ],
        ),
        sistrum: true,
      ),
    );
    collections.publish([]);
    await tester.pumpAndSettle();
    await tester.tap(findByTooltip('Add to this playlist'));
    await tester.pumpAndSettle();
    expect(find.text('Already in "Example playlist"'), findsOneWidget);
    expect(find.byType(SistrumGlassPanel), findsOneWidget);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });
}

/// A playlist that already holds every song offered to it.
class _KeptCollections extends _Collections {
  @override
  Future<bool> addTrackToPlaylist(String playlistId, Track track) async =>
      false;
}
