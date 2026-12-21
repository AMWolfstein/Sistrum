import 'package:flutter/foundation.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/app.dart';
import 'package:mornye/models/theme_settings.dart';
import 'package:mornye/theme/app_scroll_physics.dart';

void main() {
  tearDown(() {
    debugDefaultTargetPlatformOverride = null;
  });

  group('default theme style', () {
    test('stays Material on mobile', () {
      debugDefaultTargetPlatformOverride = TargetPlatform.android;
      expect(defaultAppThemeStyle(), AppThemeStyle.material);
      expect(themeStyleFromString(null), AppThemeStyle.material);
    });
  });

  group('scroll behavior', () {
    Future<ScrollPhysics> physicsFor(WidgetTester tester) async {
      late ScrollPhysics physics;
      final behavior = appScrollBehavior(disableOverscrollEffects: false);
      await tester.pumpWidget(
        Builder(
          builder: (context) {
            physics = behavior.getScrollPhysics(context);
            return const SizedBox.shrink();
          },
        ),
      );
      return physics;
    }

    testWidgets('bounces on mobile', (tester) async {
      debugDefaultTargetPlatformOverride = TargetPlatform.android;
      expect(await physicsFor(tester), isA<BouncingScrollPhysics>());
      debugDefaultTargetPlatformOverride = null;
    });

    testWidgets('the Material style glides the Android way on Android', (
      tester,
    ) async {
      Future<ScrollPhysics> material(WidgetTester tester) async {
        late ScrollPhysics physics;
        final behavior = appScrollBehavior(
          disableOverscrollEffects: false,
          materialStyle: true,
        );
        await tester.pumpWidget(
          Builder(
            builder: (context) {
              physics = behavior.getScrollPhysics(context);
              return const SizedBox.shrink();
            },
          ),
        );
        return physics;
      }

      debugDefaultTargetPlatformOverride = TargetPlatform.android;
      expect(await material(tester), isA<AndroidGlideScrollPhysics>());
      // The Mornye style keeps the plain bounce there.
      expect(await physicsFor(tester), isNot(isA<AndroidGlideScrollPhysics>()));
      debugDefaultTargetPlatformOverride = null;
    });
  });
}
