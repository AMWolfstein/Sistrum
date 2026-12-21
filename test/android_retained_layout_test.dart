import 'dart:async';

import 'package:audio_service/audio_service.dart' show PlaybackState;
import 'package:flutter/gestures.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/app.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/models/track.dart';
import 'package:mornye/providers/album_gap_fill_provider.dart';
import 'package:mornye/providers/extension_provider.dart';
import 'package:mornye/providers/music_player_provider.dart';
import 'package:mornye/providers/settings_provider.dart';
import 'package:mornye/providers/system_volume_provider.dart';
import 'package:mornye/screens/local_album_screen.dart';
import 'package:mornye/services/album_gap_fill.dart';
import 'package:mornye/services/app_navigation_service.dart';
import 'package:mornye/services/library_database.dart';
import 'package:mornye/theme/app_theme.dart';
import 'package:mornye/widgets/album_gap_fill_sheet.dart';
import 'package:mornye/widgets/album_track_tile.dart';
import 'package:mornye/widgets/app_snack_bar.dart';
import 'package:mornye/widgets/desktop/context_menu.dart';
import 'package:mornye/widgets/desktop/desktop_scroll_arrows.dart';
import 'package:mornye/widgets/expressive_button.dart';
import 'package:mornye/widgets/track_card.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'support/fixed_settings.dart';
import 'support/tooltip_finder.dart';

/// Phone and tablet behavior kept from the desktop suites that were removed
/// with the desktop shells: the app-wide fade, plain shelves, touch-only
/// cards, album track tiles and the Material gap-fill sheet.
class _Player extends MusicPlayerController {
  @override
  Future<void> setShuffle(bool enabled) async {}
}

class _Extensions extends ExtensionNotifier {
  @override
  ExtensionState build() => const ExtensionState();

  @override
  void refreshEnabledExtensionHealth({bool force = false}) {}
}

void main() {
  group('app fade', () {
    Finder appFade() => find.ancestor(
      of: find.byType(AppScaffoldMessenger),
      matching: find.byType(FadeTransition),
    );

    testWidgets('phone resizes reuse the app fade and fade on rotation', (
      tester,
    ) async {
      tester.view.physicalSize = const Size(800, 400);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            settingsProvider.overrideWith(FixedSettingsNotifier.new),
            musicPlayerControllerProvider.overrideWithValue(_Player()),
            playbackStateProvider.overrideWith(
              (_) => Stream.value(PlaybackState()),
            ),
            systemVolumeProvider.overrideWith((_) => Stream.value(0.5)),
          ],
          child: MaterialApp(
            navigatorKey: AppNavigationService.rootNavigatorKey,
            theme: AppTheme.light(),
            localizationsDelegates: appLocalizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            builder: (context, child) =>
                buildAppContent(context, child, heroAnimationsEnabled: true),
            home: const Scaffold(body: Text('content')),
          ),
        ),
      );
      await tester.pumpAndSettle();
      Animation<double> fade() =>
          tester.widget<FadeTransition>(appFade().first).opacity;
      final opacity = fade();

      for (var step = 1; step <= 5; step++) {
        tester.view.physicalSize = Size(800 - step * 10, 400);
        await tester.pump();
      }
      expect(fade(), same(opacity));
      expect(opacity.value, 1);

      tester.view.physicalSize = const Size(400, 800);
      await tester.pump();
      expect(fade(), same(opacity));
      expect(opacity.value, lessThan(1));
      await tester.pumpAndSettle();
      expect(opacity.value, 1);
    });
  });

  testWidgets('phones and tablets keep the plain shelf list', (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: Center(
          child: SizedBox(
            width: 300,
            height: 100,
            child: DesktopScrollArrows(
              builder: (context, controller) => ListView.builder(
                controller: controller,
                scrollDirection: Axis.horizontal,
                itemCount: 20,
                itemBuilder: (_, index) =>
                    SizedBox(width: 100, child: Text('Item $index')),
              ),
            ),
          ),
        ),
      ),
    );
    final mouse = await tester.createGesture(kind: PointerDeviceKind.mouse);
    addTearDown(mouse.removePointer);
    await mouse.addPointer(location: Offset.zero);
    await mouse.moveTo(tester.getCenter(find.byType(ListView)));
    await tester.pumpAndSettle();
    expect(findByTooltip('Scroll forward'), findsNothing);
    expect(
      find.ancestor(of: find.byType(ListView), matching: find.byType(Stack)),
      findsNothing,
    );
  });

  testWidgets('track cards keep the long press and ignore right-clicks', (
    tester,
  ) async {
    final log = <String>[];
    await tester.pumpWidget(
      ProviderScope(
        child: MaterialApp(
          theme: AppTheme.light(),
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: Scaffold(
            body: Builder(
              builder: (context) => TrackCard(
                leading: const SizedBox(width: 40),
                title: 'Song',
                onTap: () {},
                onLongPress: () => log.add('long-press'),
                onContextMenu: (position) => showContextMenu(
                  context,
                  position: position,
                  groups: [
                    [
                      ContextMenuAction(
                        icon: Icons.play_arrow,
                        label: 'Play',
                        onSelected: () => log.add('play'),
                      ),
                    ],
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    );

    final gesture = await tester.startGesture(
      tester.getCenter(find.text('Song')),
      kind: PointerDeviceKind.mouse,
      buttons: kSecondaryMouseButton,
    );
    await gesture.up();
    await tester.pumpAndSettle();
    expect(find.text('Play'), findsNothing);

    await tester.longPress(find.text('Song'));
    expect(log, ['long-press']);
  });

  testWidgets('phones keep the album track tiles', (tester) async {
    SharedPreferences.setMockInitialValues({});
    tester.view.physicalSize = const Size(400, 900);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    final navigator = GlobalKey<NavigatorState>();
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          currentMediaItemProvider.overrideWithBuild(
            (ref, notifier) => const Stream.empty(),
          ),
          playbackPlayingProvider.overrideWith((ref) => false),
          musicPlayerControllerProvider.overrideWithValue(_Player()),
        ],
        child: MaterialApp(
          theme: AppTheme.light(),
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          navigatorKey: navigator,
          builder: (_, child) => AppScaffoldMessenger(child: child!),
          home: const SizedBox(),
        ),
      ),
    );
    navigator.currentState!.push(
      MaterialPageRoute<void>(
        builder: (_) => LocalAlbumScreen(
          albumName: 'Album',
          artistName: 'Artist',
          tracks: [
            for (final (number, name) in [
              (1, 'Bravo'),
              (2, 'Alpha'),
              (3, 'Charlie'),
            ])
              LocalLibraryItem(
                id: '$number',
                trackName: name,
                artistName: 'Artist',
                albumName: 'Album',
                filePath: '/music/$name.flac',
                trackNumber: number,
                duration: 60 * (4 - number),
                scannedAt: DateTime(2026),
              ),
          ],
        ),
      ),
    );
    await tester.pumpAndSettle();
    expect(find.byType(AlbumTrackTile), findsNWidgets(3));
  });

  testWidgets('the album gap-fill sheet keeps its two Material buttons', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(400, 900);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    final found = AlbumGapFill(
      tracks: [
        for (var i = 0; i < 3; i++)
          Track(
            id: 't$i',
            name: 'Song $i',
            artistName: 'Artist',
            albumName: 'Album',
            duration: 200,
          ),
      ],
      albums: 2,
    );
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          settingsProvider.overrideWith(FixedSettingsNotifier.new),
          extensionProvider.overrideWith(_Extensions.new),
          albumGapFinderProvider.overrideWithValue(
            ({required onProgress, required cancelled}) async => found,
          ),
        ],
        child: MaterialApp(
          theme: AppTheme.light(),
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: Scaffold(
            body: Consumer(
              builder: (context, ref, _) => TextButton(
                onPressed: () => unawaited(showAlbumGapFill(context, ref)),
                child: const Text('Open'),
              ),
            ),
          ),
        ),
      ),
    );
    await tester.tap(find.text('Open'));
    await tester.pumpAndSettle();
    expect(find.byType(ExpressiveButton), findsNWidgets(2));
  });
}
