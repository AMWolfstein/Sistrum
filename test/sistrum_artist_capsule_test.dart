import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/album_detail_header.dart';
import 'package:sistrum/widgets/sistrum_artist_header.dart';

void main() {
  testWidgets('selection mode leaves the toolbar empty', (tester) async {
    await tester.pumpWidget(
      ProviderScope(
        child: MaterialApp(
          theme: SistrumTheme.build(Brightness.dark),
          home: const Scaffold(
            body: CustomScrollView(
              slivers: [
                SistrumArtistHeader(
                  name: 'Artist',
                  showTitle: false,
                  artwork: ColoredBox(color: Colors.grey),
                  actions: [],
                ),
              ],
            ),
          ),
        ),
      ),
    );
    expect(find.byType(SistrumActionCapsule), findsNothing);
  });
}
