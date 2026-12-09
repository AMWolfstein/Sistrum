import 'dart:io';

import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:sistrum/providers/runtime_profile_provider.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/utils/glass_state.dart';
import 'package:sistrum/utils/rendering_diagnostics.dart';
import 'package:sistrum/widgets/app_switch.dart';
import 'package:sistrum/widgets/sistrum_chrome.dart';

void main() {
  tearDown(() {
    GlassState.latest.clear();
    SistrumGlass.debugShaderFilterSupport = null;
  });

  test('the reported library version is the locked one', () {
    final lock = File('pubspec.lock').readAsStringSync();
    final block = lock.substring(lock.indexOf('\n  liquid_glass_widgets:'));
    expect(
      RegExp('version: "([^"]+)"').firstMatch(block)![1],
      liquidGlassWidgetsVersion,
    );
  });

  testWidgets('the report says why the GPU query gave nothing', (tester) async {
    const channel = MethodChannel(
      'com.amwolfstein.sistrum/rendering_diagnostics',
    );
    SharedPreferences.setMockInitialValues({});
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      channel,
      (_) async => {'gpuQueryError': 'No current OpenGL ES context'},
    );
    addTearDown(
      () => tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
        channel,
        null,
      ),
    );
    late BuildContext context;
    await tester.pumpWidget(
      ProviderScope(
        child: MaterialApp(
          theme: SistrumTheme.build(Brightness.dark),
          home: Builder(
            builder: (c) {
              context = c;
              return const SizedBox();
            },
          ),
        ),
      ),
    );

    final report = (await tester.runAsync(
      () => collectRenderingDiagnostics(context),
    ))!;

    expect(report, contains('GPU query problem: No current OpenGL ES context'));
    expect(report, contains('GPU model (OpenGL ES driver): Unavailable'));
  });

  testWidgets('a released switch lens keeps its held values', (tester) async {
    SistrumGlass.debugShaderFilterSupport = true;
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          sistrumGlassLevelProvider.overrideWithValue(SistrumGlassLevel.liquid),
        ],
        child: MaterialApp(
          theme: SistrumTheme.build(Brightness.dark),
          home: Scaffold(
            body: Center(child: AppSwitch(value: false, onChanged: (_) {})),
          ),
        ),
      ),
    );

    final press = await tester.startGesture(
      tester.getCenter(find.byType(AppSwitch)),
    );
    await tester.pump(const Duration(milliseconds: 300));
    await tester.pumpAndSettle();
    await press.up();
    await tester.pumpAndSettle();

    final lens = GlassState.latest[('switch', 'lens parameters')]!;
    expect(lens['recordedAtProgress'], 1.0);
    final decision = GlassState.latest.entries.firstWhere(
      (entry) => entry.key.$1 == 'switch' && entry.key.$2.startsWith('Premium'),
    );
    expect(decision.value, containsPair('level', 'liquid'));
    expect(decision.value, contains('contrastBlocked'));
  });

  testWidgets('the report names each surface path and its parameters', (
    tester,
  ) async {
    SharedPreferences.setMockInitialValues({'runtime_profile_tier_v1': 'high'});
    SistrumGlass.debugShaderFilterSupport = true;
    late BuildContext context;
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          sistrumGlassLevelProvider.overrideWithValue(SistrumGlassLevel.liquid),
        ],
        child: MaterialApp(
          theme: SistrumTheme.build(Brightness.dark),
          home: Builder(
            builder: (c) {
              context = c;
              return const Column(
                children: [
                  SizedBox.square(
                    dimension: 100,
                    child: SistrumGlassPanel(child: SizedBox()),
                  ),
                  SizedBox.square(
                    dimension: 100,
                    child: SistrumGlassPanel(
                      surface: 'miniPlayer',
                      samplesBackdrop: false,
                      child: SizedBox(),
                    ),
                  ),
                ],
              );
            },
          ),
        ),
      ),
    );

    final report = (await tester.runAsync(
      () => collectRenderingDiagnostics(context),
    ))!;

    expect(report, contains('[panel] Premium Liquid Glass'));
    expect(report, contains('[panel] lens parameters'));
    expect(report, contains('  refractiveIndex: '));
    expect(report, contains('[miniPlayer] Tinted surface'));
    expect(report, contains('  samplesBackdrop: false'));
    expect(
      report,
      contains('[slider] Unavailable (not built since app start)'),
    );
    expect(report, contains('Cached device tier: high'));
    expect(report, contains('Reduce motion (system): Unavailable'));
    // No native side here: nothing is guessed in its place.
    expect(report, contains('GPU model (OpenGL ES driver): Unavailable'));
    expect(
      report,
      contains('Flutter backend (engine startup log): Unavailable'),
    );
  });
}
