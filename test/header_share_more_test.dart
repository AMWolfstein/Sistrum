import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/l10n/app_localizations.dart';
import 'package:sistrum/theme/app_theme.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/album_detail_header.dart';
import 'package:sistrum/widgets/shared/context_menu.dart';
import 'package:sistrum/widgets/header_toolbar_actions.dart';
import 'package:sistrum/widgets/sistrum_context_menu.dart';

import 'support/tooltip_finder.dart';

/// A collection page whose toolbar is Share and More; [share] off leaves a
/// page with nothing to share.
Future<List<String>> _pump(
  WidgetTester tester, {
  required bool sistrum,
  bool share = true,
}) async {
  tester.view.physicalSize = const Size(1079, 2339);
  tester.view.devicePixelRatio = 2.625;
  addTearDown(tester.view.reset);
  final ran = <String>[];
  await tester.pumpWidget(
    ProviderScope(
      child: MaterialApp(
        theme: sistrum
            ? SistrumTheme.build(Brightness.light)
            : AppTheme.light(),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: Scaffold(
          body: CustomScrollView(
            slivers: [
              AlbumDetailHeader(
                title: 'Album',
                expandedHeight: 534,
                showTitleInAppBar: false,
                background: const ColoredBox(color: Colors.indigo),
                coverBuilder: (context, size) =>
                    const ColoredBox(color: Colors.indigo),
                appBarActions: [
                  HeaderShareMore(
                    onShare: share ? () => ran.add('Share') : null,
                    onMore: (button) => showHeaderMenu(
                      button,
                      groups: [
                        [
                          ContextMenuAction(
                            icon: Icons.sort,
                            label: 'Sort',
                            onSelected: () => ran.add('Sort'),
                          ),
                        ],
                      ],
                    ),
                  ),
                ],
              ),
              const SliverToBoxAdapter(child: SizedBox(height: 2000)),
            ],
          ),
        ),
      ),
    ),
  );
  await tester.pumpAndSettle();
  return ran;
}

void main() {
  for (final sistrum in [false, true]) {
    final style = sistrum ? 'Sistrum' : 'Material';

    testWidgets('Share sits before More and both work ($style)', (
      tester,
    ) async {
      final ran = await _pump(tester, sistrum: sistrum);
      final share = tester.getRect(findByTooltip('Share').first);
      final more = tester.getRect(findByTooltip('Show menu').first);
      expect(share.right, lessThanOrEqualTo(more.left));
      // One glass capsule in Sistrum, two buttons apart in Material.
      expect(
        find.byType(SistrumActionCapsule),
        sistrum ? findsOneWidget : findsNothing,
      );
      if (!sistrum) expect(more.left - share.right, 8);

      await tester.tap(findByTooltip('Share').first);
      await tester.pumpAndSettle();
      await tester.tap(findByTooltip('Show menu').first);
      await tester.pumpAndSettle();
      await tester.tap(find.text('Sort'));
      await tester.pumpAndSettle();
      expect(ran, ['Share', 'Sort']);
    });

    testWidgets('a page with nothing to share shows More alone ($style)', (
      tester,
    ) async {
      await _pump(tester, sistrum: sistrum, share: false);
      expect(findByTooltip('Share'), findsNothing);
      expect(findByTooltip('Show menu'), findsWidgets);
      expect(find.byType(SistrumActionCapsule), findsNothing);
    });
  }

  group('a closing More menu in Sistrum', () {
    bool glassHidden(WidgetTester tester) => !tester
        .widget<Visibility>(
          find
              .descendant(
                of: find.byType(SistrumContextMenu),
                matching: find.byType(Visibility),
              )
              .first,
        )
        .visible;

    Future<void> startClosing(WidgetTester tester) async {
      await tester.tap(findByTooltip('Show menu').first);
      await tester.pumpAndSettle();
      expect(find.byType(SistrumContextMenu), findsOneWidget);
      await tester.tapAt(const Offset(8, 800));
      await tester.pump();
    }

    testWidgets('leaves no round drop on a shared capsule', (tester) async {
      await _pump(tester, sistrum: true);
      double moreScale() => tester
          .widget<ScaleTransition>(
            find
                .descendant(
                  of: find.byType(SistrumMenuReturn),
                  matching: find.byType(ScaleTransition),
                )
                .last,
          )
          .scale
          .value;
      expect(moreScale(), 1);
      await startClosing(tester);
      await tester.pump(const Duration(milliseconds: 160));
      await tester.pump(const Duration(milliseconds: 60));
      // The glass presses the glyph back as it reaches it, then is gone.
      expect(moreScale(), lessThan(0.95));
      await tester.pump(const Duration(milliseconds: 15));
      expect(glassHidden(tester), isTrue);
      await tester.pumpAndSettle();
      expect(moreScale(), 1);
      expect(tester.takeException(), isNull);
    });

    testWidgets('returns as a drop to a round button', (tester) async {
      await _pump(tester, sistrum: true, share: false);
      expect(find.byType(SistrumMenuReturn), findsNothing);
      await startClosing(tester);
      await tester.pump(const Duration(milliseconds: 235));
      expect(glassHidden(tester), isFalse);
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
    });
  });
}
