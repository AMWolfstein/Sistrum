import 'package:cupertino_ui/cupertino_ui.dart' show CupertinoTextField;
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/models/library_database_models.dart';
import 'package:mornye/screens/track_metadata_screen.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/metadata_barcode.dart';
import 'package:mornye/widgets/metadata_text_field.dart';
import 'package:mornye/widgets/mornye_metadata_row.dart';

Widget _app(ThemeData theme, Widget home) => ProviderScope(
  child: MaterialApp(
    theme: theme,
    localizationsDelegates: AppLocalizations.localizationsDelegates,
    supportedLocales: AppLocalizations.supportedLocales,
    home: home,
  ),
);

final _item = LocalLibraryItem(
  id: '/music/night-drive.flac',
  filePath: '/music/night-drive.flac',
  trackName: 'Night Drive',
  artistName: 'Some Band',
  albumName: 'Far Roads',
  scannedAt: DateTime(2026),
);

Future<void> _pumpPage(
  WidgetTester tester, {
  required ThemeData theme,
  Size size = const Size(1400, 1000),
}) async {
  tester.view.physicalSize = size;
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  await tester.pumpWidget(_app(theme, TrackMetadataScreen(localItem: _item)));
  await tester.pump();
  await tester.pump(const Duration(milliseconds: 300));
}

void main() {
  testWidgets('Mornye on a phone keeps its stacked rows in cards', (
    tester,
  ) async {
    await _pumpPage(
      tester,
      theme: MornyeTheme.build(Brightness.dark),
      size: const Size(800, 1600),
    );

    expect(find.byType(MornyeMetadataRow), findsWidgets);
    final label = find.text('Track name');
    final fill = MornyeTheme.controlFill(tester.element(label));
    expect(
      find.ancestor(
        of: label,
        matching: find.byWidgetPredicate(
          (widget) => widget is Material && widget.color == fill,
        ),
      ),
      findsOneWidget,
    );
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('an editor field on a phone', (tester) async {
    final controller = TextEditingController(text: 'Night Drive');
    addTearDown(controller.dispose);
    final theme = MornyeTheme.build(Brightness.dark);
    await tester.pumpWidget(
      _app(
        theme,
        Scaffold(
          body: Column(
            children: [
              MetadataTextField(theme.colorScheme, 'Title', controller),
              const MetadataBarcode(value: '0123456789012', label: 'UPC'),
            ],
          ),
        ),
      ),
    );

    final label = find.text('Title');
    expect(find.byType(CupertinoTextField), findsOneWidget);
    expect(
      tester.getTopLeft(label).dy,
      lessThan(tester.getTopLeft(find.byType(CupertinoTextField)).dy),
    );
    // The barcode keeps its titled card unless asked to be compact.
    expect(find.text('UPC'), findsOneWidget);
  });

  testWidgets('a compact barcode shows only its plate', (tester) async {
    await tester.pumpWidget(
      _app(
        MornyeTheme.build(Brightness.dark),
        const Scaffold(
          body: MetadataBarcode(
            value: '0123456789012',
            label: 'UPC',
            compact: true,
          ),
        ),
      ),
    );
    expect(find.text('UPC'), findsNothing);
    expect(find.text('0123456789012'), findsOneWidget);
  });
}
