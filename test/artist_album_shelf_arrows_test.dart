import 'package:material_ui/material_ui.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/models/track.dart';
import 'package:sistrum/providers/track_provider.dart';
import 'package:sistrum/screens/artist_screen.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  ArtistAlbum album(int index, String type) => ArtistAlbum(
    id: '$type-$index',
    name: '$type $index',
    releaseDate: '2020-01-01',
    totalTracks: 10,
    albumType: type,
    artists: 'Example Artist',
  );

  Future<void> open(
    WidgetTester tester, {
    required List<ArtistAlbum> albums,
    required bool sistrum,
    Size size = const Size(430, 900),
  }) async {
    SharedPreferences.setMockInitialValues({});
    tester.view.physicalSize = size;
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    const channel = MethodChannel('com.amwolfstein.sistrum/backend');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(channel, (_) async => null);
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    await tester.pumpWidget(
      ProviderScope(
        child: MaterialApp(
          theme: sistrum ? SistrumTheme.build(Brightness.dark) : null,
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: ArtistScreen(
            artistId: 'example-artist',
            artistName: 'Example Artist',
            albums: albums,
            topTracks: const [
              Track(
                id: 'example-song',
                name: 'Example Song',
                artistName: 'Example Artist',
                albumName: 'Example Album',
                duration: 180,
              ),
            ],
          ),
        ),
      ),
    );
    await tester.pump(const Duration(seconds: 1));
  }

  for (final sistrum in [false, true]) {
    testWidgets(
      'a long shelf opens every album in a grid (Sistrum: $sistrum)',
      (tester) async {
        await open(
          tester,
          sistrum: sistrum,
          albums: [
            for (var i = 0; i < 9; i++) album(i, 'album'),
            album(0, 'single'),
          ],
        );
        final albums = find.byKey(const ValueKey('artist-albums'));
        await tester.scrollUntilVisible(
          albums,
          200,
          scrollable: find.byType(Scrollable).first,
        );
        final showAll = sistrum
            ? find.bySemanticsLabel('Show all Albums')
            : find.text('Show all');
        expect(showAll, findsWidgets);
        await tester.ensureVisible(showAll.first);
        await tester.pump(const Duration(seconds: 1));
        await tester.tap(showAll.first);
        await tester.pump();
        // Frames that come on time: one long step would read as a late frame.
        for (var i = 0; i < 50; i++) {
          await tester.pump(const Duration(milliseconds: 16));
        }
        await tester.pump(const Duration(seconds: 1));
        expect(albums, findsNothing);

        // Two columns on a phone: nine albums, more than the shelf shows, and
        // no single from the shelf beside it.
        final first = tester.getRect(find.text('album 0'));
        final second = tester.getRect(find.text('album 1'));
        expect(second.left, greaterThan(first.right));
        expect(
          tester.getRect(find.text('album 2')).top,
          greaterThan(first.top),
        );
        expect(find.text('single 0'), findsNothing);
        expect(tester.takeException(), isNull);

        await tester.pumpWidget(const SizedBox());
        await tester.pump(const Duration(seconds: 1));
      },
    );
  }

  testWidgets('album covers line up with the shelf heading', (tester) async {
    await open(
      tester,
      sistrum: false,
      albums: [for (var i = 0; i < 4; i++) album(i, 'album')],
    );
    final heading = find.textContaining('Albums (');
    await tester.scrollUntilVisible(
      heading,
      200,
      scrollable: find.byType(Scrollable).first,
    );
    final cover = find
        .descendant(
          of: find.byKey(const ValueKey('album-0')),
          matching: find.byType(SizedBox),
        )
        .first;
    expect(tester.getTopLeft(cover).dx, tester.getTopLeft(heading).dx);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
    await tester.pump(const Duration(seconds: 1));
  });

  testWidgets('a shelf that fits its pane offers no grid', (tester) async {
    await open(
      tester,
      sistrum: false,
      albums: [for (var i = 0; i < 2; i++) album(i, 'album')],
    );
    await tester.scrollUntilVisible(
      find.byKey(const ValueKey('artist-albums')),
      200,
      scrollable: find.byType(Scrollable).first,
    );
    expect(find.text('Show all'), findsNothing);
    await tester.pumpWidget(const SizedBox());
    await tester.pump(const Duration(seconds: 1));
  });
}
