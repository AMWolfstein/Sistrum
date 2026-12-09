import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_3_expressive/material_3_expressive.dart'
    show M3EButton;
import 'package:sistrum/models/settings.dart';
import 'package:sistrum/utils/adaptive_layout.dart';
import 'package:sistrum/widgets/animation_utils.dart';
import 'package:sistrum/widgets/shared/scroll_arrows.dart';

import 'support/search_results_fixture.dart';

// Tall enough for every section of the All view.
const _desktop = Size(1280, 1800);
const _tablet = Size(1180, 1800);

const _grid = AppSettings(
  searchProvider: 'example',
  hasSearchedBefore: true,
  searchViewMode: 'grid',
);

/// The list or grid view tool: a tooltip button on Sistrum, a tool in the
/// grouped toolbar on Material.
Finder _viewTool(String tooltip) => find
    .byWidgetPredicate(
      (widget) =>
          (widget is Tooltip && widget.message == tooltip) ||
          (widget is M3EButton && widget.tooltip == tooltip),
    )
    .hitTestable();

/// The cover cell of the fixture's song [index]; its key also carries the
/// result index.
Finder _songCell(int index) => find.byWidgetPredicate((widget) {
  final key = widget.key;
  return key is ValueKey<String> && key.value.startsWith('track-track-$index#');
});

void main() {
  testWidgets('Sistrum All view opens with Search Results cards', (
    tester,
  ) async {
    await pumpSearchFixture(
      tester,
      size: const Size(1000, 1800),
      sistrum: true,
      desktop: true,
      settings: _grid,
      results: SearchFixtureResults(count: 3, songCount: 8),
      filters: searchFixtureAllFilters,
    );
    // A song first, then the album, more songs and the playlist.
    Finder card(String key) => find.byKey(ValueKey(key));
    expect(card('top-album-album-0'), findsOneWidget);
    expect(card('top-playlist-playlist-0'), findsOneWidget);
    final album = tester.getRect(card('top-album-album-0'));
    final playlist = tester.getRect(card('top-playlist-playlist-0'));
    expect(album.height, searchTopResultHeight);
    expect(album.top, lessThan(playlist.top));
    expect(playlist.left, greaterThan(album.left));
    final segments = find.textContaining(' · ');
    expect(segments.evaluate().length, 6);
    // Artists go by name alone, bigger than a phone's list row.
    final artist = tester.getSize(
      find.byKey(const ValueKey('artist-artist-0')),
    );
    final albumCell = tester.getSize(
      find.byKey(const ValueKey('album-album-0')),
    );
    expect(artist.width, lessThan(albumCell.width));
    expect(tester.takeException(), isNull);
  });

  for (final sistrum in [false, true]) {
    final style = sistrum ? 'Sistrum' : 'Material';

    testWidgets('$style wide results keep the rows until grid is picked', (
      tester,
    ) async {
      await pumpSearchFixture(
        tester,
        size: _desktop,
        sistrum: sistrum,
        desktop: true,
        results: SearchFixtureResults(count: 3, songCount: 8),
        filters: searchFixtureAllFilters,
      );
      expect(_songCell(0), findsNothing);
      expect(find.byType(ScrollArrows), findsNothing);
      expect(find.text('Found track 7'), findsOneWidget);

      await tester.tap(_viewTool('Grid'));
      await tester.pumpAndSettle();
      expect(_songCell(0), findsOneWidget);
      expect(find.byType(ScrollArrows), findsNWidgets(4));
      expect(_viewTool('Grid'), findsNothing);

      await tester.tap(_viewTool('List'));
      await tester.pumpAndSettle();
      expect(_songCell(0), findsNothing);
      expect(_viewTool('Grid'), findsOneWidget);
      expect(tester.takeException(), isNull);
    });

    testWidgets('$style artist filter keeps the shaped avatars', (
      tester,
    ) async {
      await pumpSearchFixture(
        tester,
        size: _desktop,
        sistrum: sistrum,
        desktop: true,
        settings: _grid,
        results: SearchFixtureResults(count: 4),
        filters: searchFixtureAllFilters,
      );
      await tester.tap(find.text(sistrum ? 'Artists' : 'Artists filter'));
      await tester.pumpAndSettle();
      final cell = find.byKey(const ValueKey('artist-artist-0'));
      expect(cell, findsOneWidget);
      expect(
        find.descendant(
          of: cell,
          matching: find.byType(sistrum ? ClipRRect : ClipPath),
        ),
        findsWidgets,
      );
      // Artist names sit centered under the avatar.
      expect(
        tester.getCenter(find.text('Found artist 0')).dx,
        moreOrLessEquals(tester.getCenter(cell).dx, epsilon: 0.5),
      );
      expect(tester.takeException(), isNull);
    });

    testWidgets('$style wide All view shows one shelf per kind', (
      tester,
    ) async {
      final results = SearchFixtureResults(count: 3, songCount: 8);
      await pumpSearchFixture(
        tester,
        size: _desktop,
        sistrum: sistrum,
        desktop: true,
        settings: _grid,
        results: results,
        filters: searchFixtureAllFilters,
      );
      expect(results.requestedFilters, [null]);

      // Material opens with songs, as covers like every other kind. Sistrum
      // opens with a mixed preview, and songs follow the albums.
      final headers = [
        for (final title in [
          if (sistrum) ...[
            'Search Results',
            'Artists',
            'Albums',
            'Songs',
            'Playlists',
          ] else ...[
            'Songs',
            'Artists',
            'Albums',
            'Playlists',
          ],
        ])
          tester.getTopLeft(find.text(title)).dy,
      ];
      expect(headers, orderedEquals([...headers]..sort()));
      // Sort ends the filter row, so each Show all ends its own header.
      final sortTop = tester.getCenter(find.text('Sort').hitTestable()).dy;
      expect(sortTop, lessThan(headers.first));
      if (!sistrum) {
        expect(
          tester.getCenter(find.text('All')).dy,
          moreOrLessEquals(sortTop, epsilon: 12),
        );
      }
      final songShelf = find.byKey(const ValueKey('search-shelf-track'));
      expect(songShelf, findsOneWidget);
      expect(
        find.descendant(of: songShelf, matching: _songCell(0)),
        findsOneWidget,
      );
      expect(
        tester.getSize(_songCell(0)).width,
        tester.getSize(find.byKey(const ValueKey('album-album-0'))).width,
      );

      // One sideways shelf per kind, with arrows for the mouse.
      for (final kind in ['artist', 'album', 'playlist']) {
        final shelf = find.byKey(ValueKey('search-shelf-$kind'));
        expect(shelf, findsOneWidget);
        expect(
          find.descendant(
            of: shelf,
            matching: find.byKey(ValueKey('$kind-$kind-0')),
          ),
          findsOneWidget,
        );
      }
      expect(find.byType(ScrollArrows), findsNWidgets(4));
      // Only Sistrum's mixed preview cards form a grid.
      expect(find.byType(SliverGrid), sistrum ? findsOneWidget : findsNothing);

      // Show all switches to that kind's filter.
      await tester.tap(find.bySemanticsLabel('Show all Albums'));
      await tester.pumpAndSettle();
      expect(results.requestedFilters.last, 'album');
      expect(find.byType(SliverGrid), findsOneWidget);

      await tester.tap(find.text('All'));
      await tester.pumpAndSettle();
      await tester.tap(find.bySemanticsLabel('Show all Songs'));
      await tester.pumpAndSettle();
      expect(results.requestedFilters.last, 'track');
      expect(find.byType(SliverGrid), findsOneWidget);
      expect(_songCell(7), findsOneWidget);
      expect(tester.takeException(), isNull);
    });

    testWidgets('$style tablet All view shelves songs without a filter', (
      tester,
    ) async {
      final results = SearchFixtureResults(count: 2, songCount: 8);
      await pumpSearchFixture(
        tester,
        size: _tablet,
        sistrum: sistrum,
        settings: _grid,
        results: results,
        filters: searchFixtureCollectionFilters,
      );
      // Without a songs filter to switch to, the shelf holds every song.
      expect(find.byKey(const ValueKey('search-shelf-track')), findsOneWidget);
      expect(find.byKey(const ValueKey('search-shelf-album')), findsOneWidget);
      expect(find.bySemanticsLabel('Show all Songs'), findsNothing);
      expect(find.bySemanticsLabel('Show all Albums'), findsOneWidget);
      expect(results.requestedFilters, [null]);
      expect(tester.takeException(), isNull);
    });

    testWidgets('$style song covers activate like the phone row', (
      tester,
    ) async {
      // Without a download extension, a song tap ends in this notice.
      const settings = AppSettings(
        searchProvider: 'example',
        hasSearchedBefore: true,
        askQualityBeforeDownload: false,
        deduplicateDownloads: false,
        searchViewMode: 'grid',
      );
      const notice = 'No extensions with download provider';

      await pumpSearchFixture(
        tester,
        size: const Size(820, 1400),
        sistrum: sistrum,
        desktop: true,
        settings: settings,
      );
      // A narrow window keeps the rows.
      expect(_songCell(0), findsNothing);
      await tester.tap(find.text('Found track 0'));
      await tester.pump();
      expect(find.text(notice), findsOneWidget);

      await pumpSearchFixture(
        tester,
        size: _desktop,
        sistrum: sistrum,
        desktop: true,
        settings: settings,
        filters: searchFixtureAllFilters,
      );
      await tester.tap(find.text(sistrum ? 'Songs' : 'Songs filter'));
      await tester.pumpAndSettle();
      expect(find.byType(SliverGrid), findsOneWidget);
      expect(_songCell(0), findsOneWidget);
      expect(find.text(notice), findsNothing);
      await tester.tap(find.text('Found track 0'));
      await tester.pump();
      expect(find.text(notice), findsOneWidget);
      expect(tester.takeException(), isNull);
    });

    testWidgets('$style wide loading skeletons match the loaded geometry', (
      tester,
    ) async {
      const albumSettings = AppSettings(
        searchProvider: 'example',
        hasSearchedBefore: true,
        defaultSearchTab: 'album',
        searchViewMode: 'grid',
      );
      await pumpSearchFixture(
        tester,
        size: _desktop,
        sistrum: sistrum,
        desktop: true,
        settings: albumSettings,
        filters: searchFixtureAllFilters,
        results: SearchFixtureResults(holdLoading: true),
      );
      final skeleton = find.byType(HomeSearchSkeleton);
      expect(skeleton, findsOneWidget);
      // The cover placeholders: the largest square boxes.
      double largestBox() => find
          .descendant(of: skeleton, matching: find.byType(SkeletonBox))
          .evaluate()
          .map((element) => element.size!)
          .where((size) => size.width == size.height)
          .map((size) => size.width)
          .reduce((a, b) => a > b ? a : b);
      final skeletonCover = largestBox();

      await pumpSearchFixture(
        tester,
        size: _desktop,
        sistrum: sistrum,
        desktop: true,
        settings: albumSettings,
        filters: searchFixtureAllFilters,
        results: SearchFixtureResults(count: 6),
      );
      expect(
        tester.getSize(find.byKey(const ValueKey('album-album-0'))).width,
        skeletonCover,
      );

      // The Songs filter loads as the same cover grid.
      const songSettings = AppSettings(
        searchProvider: 'example',
        hasSearchedBefore: true,
        defaultSearchTab: 'track',
        searchViewMode: 'grid',
      );
      await pumpSearchFixture(
        tester,
        size: _desktop,
        sistrum: sistrum,
        desktop: true,
        settings: songSettings,
        filters: searchFixtureAllFilters,
        results: SearchFixtureResults(holdLoading: true),
      );
      expect(largestBox(), skeletonCover);

      // The All view loads as shelves, songs included.
      await pumpSearchFixture(
        tester,
        size: _desktop,
        sistrum: sistrum,
        desktop: true,
        settings: _grid,
        filters: searchFixtureAllFilters,
        results: SearchFixtureResults(holdLoading: true),
      );
      expect(find.byType(TrackListSkeleton), findsNothing);
      final shelfCover = largestBox();
      if (!sistrum) expect(shelfCover, searchCoverShelfExtent);
      await pumpSearchFixture(
        tester,
        size: _desktop,
        sistrum: sistrum,
        desktop: true,
        settings: _grid,
        filters: searchFixtureAllFilters,
        results: SearchFixtureResults(count: 3, songCount: 8),
      );
      expect(
        tester.getSize(find.byKey(const ValueKey('album-album-0'))).width,
        shelfCover,
      );
      expect(tester.takeException(), isNull);
    });

    testWidgets('$style grid flows right to left in Arabic layouts', (
      tester,
    ) async {
      await pumpSearchFixture(
        tester,
        size: _desktop,
        sistrum: sistrum,
        desktop: true,
        brightness: Brightness.light,
        textDirection: TextDirection.rtl,
        settings: _grid,
        filters: searchFixtureAllFilters,
        results: SearchFixtureResults(count: 3),
      );
      await tester.tap(find.text(sistrum ? 'Albums' : 'Albums filter'));
      await tester.pumpAndSettle();
      expect(
        tester.getCenter(find.byKey(const ValueKey('album-album-0'))).dx,
        greaterThan(
          tester.getCenter(find.byKey(const ValueKey('album-album-1'))).dx,
        ),
      );
      expect(tester.takeException(), isNull);
    });
  }
}
