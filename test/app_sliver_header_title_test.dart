import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/album_detail_header.dart';
import 'package:sistrum/widgets/app_sliver_header.dart';
import 'package:sistrum/widgets/header_toolbar_actions.dart';

const _title =
    'A very long album title that must never run under the header controls';

Future<ScrollController> _pump(
  WidgetTester tester, {
  required double width,
  required double textScale,
  required int actions,
  required bool grouped,
  double statusBar = 0,
}) async {
  tester.view.physicalSize = Size(width, 800);
  tester.view.devicePixelRatio = 1;
  tester.view.padding = FakeViewPadding(top: statusBar);
  addTearDown(tester.view.reset);
  final controller = ScrollController();
  addTearDown(controller.dispose);
  final buttons = [
    for (var index = 0; index < actions; index++)
      HeaderCircleButton(
        icon: Icons.tune,
        tooltip: 'Action $index',
        onPressed: () {},
      ),
  ];
  await tester.pumpWidget(
    ProviderScope(
      child: MaterialApp(
        theme: SistrumTheme.build(Brightness.light),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        builder: (context, child) => MediaQuery(
          data: MediaQuery.of(
            context,
          ).copyWith(textScaler: TextScaler.linear(textScale)),
          child: child!,
        ),
        home: Scaffold(
          body: CustomScrollView(
            controller: controller,
            slivers: [
              AppSliverHeader.page(
                title: _title,
                actions: [
                  if (grouped)
                    HeaderToolbarGroup(children: buttons)
                  else
                    ...buttons,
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
  return controller;
}

void main() {
  for (final width in [320.0, 360.0]) {
    for (final textScale in [1.0, 2.0]) {
      for (final (grouped, statusBar) in [
        (false, 0.0),
        (true, 0.0),
        (false, 48.0),
        (true, 48.0),
      ]) {
        testWidgets('title clears the header controls at ${width.toInt()} pt, '
            '${textScale}x${grouped ? ', grouped actions' : ''}'
            '${statusBar > 0 ? ', tall status bar' : ''}', (tester) async {
          final controller = await _pump(
            tester,
            width: width,
            textScale: textScale,
            actions: grouped ? 2 : 1,
            grouped: grouped,
            statusBar: statusBar,
          );
          final appBar = tester.widget<SliverAppBar>(find.byType(SliverAppBar));
          final collapse = appBar.expandedHeight! - kToolbarHeight;

          Future<void> check(String phase, double offset) async {
            controller.jumpTo(offset);
            await tester.pumpAndSettle();
            final title = tester.getRect(find.text(_title));
            final back = tester.getRect(find.byTooltip('Back'));
            final action = find.byTooltip('Action 0');
            final capsule = find.ancestor(
              of: action,
              matching: find.byType(SistrumActionCapsule),
            );
            final actions = tester.getRect(
              capsule.evaluate().isNotEmpty ? capsule : action,
            );
            expect(
              title.overlaps(back),
              isFalse,
              reason: '$phase title $title overlaps back $back',
            );
            expect(
              title.overlaps(actions),
              isFalse,
              reason: '$phase title $title overlaps actions $actions',
            );
            if (phase == 'collapsed') {
              expect(title.left, greaterThanOrEqualTo(back.right - 0.1));
              expect(title.right, lessThanOrEqualTo(actions.left + 0.1));
            }
          }

          await check('expanded', 0);
          await check('mid-collapse', collapse / 2);
          await check('collapsed', collapse);
          expect(tester.takeException(), isNull);
        });
      }
    }
  }
}
