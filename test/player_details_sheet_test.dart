import 'package:audio_service/audio_service.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:sistrum/controllers/player_metadata_controller.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/theme/app_theme.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/app_bottom_sheet.dart';
import 'package:sistrum/widgets/sistrum_metadata_row.dart';
import 'package:sistrum/widgets/sistrum_player_details_sheet.dart';
import 'package:sistrum/widgets/player_details_sheet.dart';

const _item = MediaItem(
  id: 'song',
  title: 'A song',
  artist: 'An artist',
  album: 'An album',
  extras: {'source': 'https://example.com/song.flac'},
);

void main() {
  setUp(() => SharedPreferences.setMockInitialValues({}));

  Future<void> open(
    WidgetTester tester, {
    required bool sistrum,
    MediaItem item = _item,
  }) async {
    final metadata = PlayerMetadataController(
      readMetadata: (_) async => const {},
    );
    addTearDown(metadata.dispose);
    await tester.pumpWidget(
      ProviderScope(
        child: MaterialApp(
          theme: sistrum
              ? SistrumTheme.build(Brightness.light)
              : AppTheme.light(),
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: Builder(
            builder: (context) => Scaffold(
              body: TextButton(
                onPressed: () => showPlayerDetailsSheet(
                  context,
                  Theme.of(context).colorScheme,
                  metadata: metadata,
                  mediaItem: item,
                ),
                child: const Text('open'),
              ),
            ),
          ),
        ),
      ),
    );
    await tester.tap(find.text('open'));
    await tester.pumpAndSettle();
  }

  testWidgets('Material phones open the shared sheet with its handle', (
    tester,
  ) async {
    await open(tester, sistrum: false);
    final sheet = tester.widget<BottomSheet>(find.byType(BottomSheet));
    expect(sheet.showDragHandle, isNot(true));
    expect(find.byType(AppSheetHandle), findsOneWidget);
    expect(find.byType(AppBottomSheet), findsOneWidget);
    expect(find.text('Details'), findsOneWidget);
    expect(find.text('A song · An artist'), findsOneWidget);
    expect(find.text('An album'), findsOneWidget);
    expect(tester.takeException(), isNull);
  });

  for (final desktop in [false]) {
    testWidgets(
      'Sistrum keeps its glass details on ${desktop ? 'desktop' : 'phones'}',
      (tester) async {
        await open(tester, sistrum: true);
        expect(find.byType(SistrumPlayerDetailsSheet), findsOneWidget);
        expect(find.byType(AppBottomSheet), findsNothing);
        expect(find.byType(AppSheetHandle), findsOneWidget);
        expect(
          find.byKey(const ValueKey('app-sheet-dialog')),
          desktop ? findsOneWidget : findsNothing,
        );
        expect(tester.takeException(), isNull);
      },
    );
  }

  testWidgets('the Material sheet ends at its last row', (tester) async {
    await open(tester, sistrum: false);
    final list = find.byType(ListView);
    final viewport = tester.state<ScrollableState>(
      find.descendant(of: list, matching: find.byType(Scrollable)),
    );
    final screen =
        tester.view.physicalSize.height / tester.view.devicePixelRatio;
    // Three rows fill their list, and the sheet is no taller than them.
    expect(viewport.position.maxScrollExtent, 0);
    expect(tester.getSize(list).height, lessThan(screen * 0.4));
    expect(
      tester.getBottomLeft(list).dy -
          tester.getBottomLeft(find.text('An album')).dy,
      lessThan(48),
    );
  });

  for (final desktop in [false]) {
    testWidgets('the Sistrum ${desktop ? 'dialog' : 'sheet'} ends at its '
        'last row', (tester) async {
      await open(tester, sistrum: true);
      final list = find.byType(CustomScrollView);
      final rows = find.byType(SistrumMetadataRow);
      // Only the list's own padding follows the last row.
      expect(
        tester.getBottomLeft(list).dy - tester.getBottomLeft(rows.last).dy,
        moreOrLessEquals(24),
      );
      expect(tester.takeException(), isNull);
    });
  }

  testWidgets('Sistrum decodes the cover at its thumbnail size', (
    tester,
  ) async {
    await open(
      tester,
      sistrum: true,
      item: _item.copyWith(artUri: Uri.file('/covers/song.jpg')),
    );
    final image = tester.widget<Image>(
      find.descendant(
        of: find.byType(SistrumPlayerDetailsSheet),
        matching: find.byType(Image),
      ),
    );
    final provider = image.image as ResizeImage;
    expect(provider.width, (70 * tester.view.devicePixelRatio).ceil());
    expect(provider.height, isNull);
  });
}
