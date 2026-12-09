import 'package:cupertino_ui/cupertino_ui.dart'
    show CupertinoActivityIndicator, CupertinoSliverRefreshControl;
import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/app_refresh_indicator.dart';
import 'package:sistrum/widgets/app_sliver_header.dart';

void main() {
  late int refreshes;

  Future<void> settle(WidgetTester tester) async {
    for (var i = 0; i < 120; i++) {
      await tester.pump(const Duration(milliseconds: 16));
    }
  }

  group('Sistrum', () {
    Future<void> pumpSistrum(
      WidgetTester tester, {
      required bool bounces,
      bool sistrum = true,
    }) async {
      refreshes = 0;
      await tester.pumpWidget(
        // A Sistrum page puts its back button on glass, which reads the
        // glass settings.
        ProviderScope(
          child: MaterialApp(
            theme: sistrum ? SistrumTheme.build(Brightness.light) : null,
            // Phones bounce unless the low-end profile turns overscroll off.
            scrollBehavior: const MaterialScrollBehavior().copyWith(
              physics: bounces
                  ? const BouncingScrollPhysics(
                      parent: AlwaysScrollableScrollPhysics(),
                    )
                  : const ClampingScrollPhysics(
                      parent: AlwaysScrollableScrollPhysics(),
                    ),
            ),
            home: Scaffold(
              body: AppRefreshIndicator(
                onRefresh: () async {
                  refreshes++;
                  await Future<void>.delayed(const Duration(milliseconds: 300));
                },
                child: CustomScrollView(
                  slivers: [
                    const AppSliverHeader.page(title: 'Page'),
                    AppRefreshIndicator.sliver(),
                    SliverList.builder(
                      itemCount: 40,
                      itemBuilder: (_, i) =>
                          SizedBox(height: 80, child: Text('row $i')),
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      );
    }

    Future<void> pull(WidgetTester tester) async {
      final gesture = await tester.startGesture(
        tester.getCenter(find.text('row 2')),
      );
      for (var i = 0; i < 8; i++) {
        await gesture.moveBy(const Offset(0, 40));
        await tester.pump(const Duration(milliseconds: 16));
      }
      expect(find.byType(CupertinoActivityIndicator), findsOneWidget);
      expect(find.byType(RefreshProgressIndicator), findsNothing);
      await gesture.up();
    }

    testWidgets('pulls with the Cupertino refresh control', (tester) async {
      await pumpSistrum(tester, bounces: true);
      expect(find.byType(RefreshIndicator), findsNothing);
      await pull(tester);
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 100));
      expect(refreshes, 1);
      await settle(tester);
      expect(find.byType(CupertinoActivityIndicator), findsNothing);
    });

    testWidgets('keeps the indicator when lists do not bounce', (tester) async {
      await pumpSistrum(tester, bounces: false);
      expect(find.byType(RefreshIndicator), findsOneWidget);
      expect(find.byType(CupertinoSliverRefreshControl), findsNothing);
    });

    testWidgets('Material leaves the sliver empty', (tester) async {
      await pumpSistrum(tester, bounces: true, sistrum: false);
      expect(find.byType(CupertinoSliverRefreshControl), findsNothing);
    });
  });
}
