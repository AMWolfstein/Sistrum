import 'dart:io';
import 'dart:ui' as ui;

import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/services/audio_analysis_cache.dart';
import 'package:mornye/services/hires_check_service.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/app_content_card.dart';
import 'package:mornye/widgets/audio_analysis_widget.dart';
import 'package:mornye/widgets/hires_report_view.dart';
import 'package:mornye/widgets/settings_form_choice.dart';

Widget _app(Widget child) => ProviderScope(
  child: MaterialApp(
    theme: MornyeTheme.build(Brightness.dark),
    localizationsDelegates: AppLocalizations.localizationsDelegates,
    supportedLocales: AppLocalizations.supportedLocales,
    home: Scaffold(body: SingleChildScrollView(child: child)),
  ),
);

void main() {
  final binding = TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('plugins.flutter.io/path_provider');
  late Directory root;

  setUp(() async {
    root = await Directory.systemTemp.createTemp('analysis-');
    binding.defaultBinaryMessenger.setMockMethodCallHandler(
      channel,
      (_) async => '${root.path}/support',
    );
  });

  tearDown(() async {
    binding.defaultBinaryMessenger.setMockMethodCallHandler(channel, null);
    await root.delete(recursive: true);
  });

  Future<void> showAnalysis(WidgetTester tester) async {
    tester.view.physicalSize = const Size(900, 2400);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    final path = '${root.path}/song.flac';
    await tester.runAsync(() async {
      await File(path).writeAsBytes([1, 2, 3, 4]);
      await AudioAnalysisDiskCache.saveToCache(
        path,
        AudioAnalysisData(
          filePath: path,
          fileSize: 4,
          codec: 'flac',
          sampleRate: 44100,
          channels: 2,
          bitsPerSample: 16,
          duration: 200,
          bitrate: 900000,
          bitDepth: '16-bit',
          dynamicRange: 12,
          peakAmplitude: -1,
          rmsLevel: -13,
          totalSamples: 8820000,
        ),
      );
      final recorder = ui.PictureRecorder();
      Canvas(recorder).drawRect(
        const Rect.fromLTWH(0, 0, 8, 4),
        Paint()..color = Colors.orange,
      );
      final image = await recorder.endRecording().toImage(8, 4);
      await AudioAnalysisDiskCache.saveSpectrogramToCache(
        path,
        image,
        channel: -1,
      );
    });
    await tester.pumpWidget(_app(AudioAnalysisCard(filePath: path)));
    for (
      var i = 0;
      i < 50 &&
          find
              .byKey(const ValueKey('audio-analysis-save-spectrogram'))
              .evaluate()
              .isEmpty;
      i++
    ) {
      await tester.runAsync(
        () => Future<void>.delayed(const Duration(milliseconds: 20)),
      );
      await tester.pump();
    }
  }

  testWidgets('a phone keeps the analysis card and its chips', (tester) async {
    await showAnalysis(tester);

    expect(find.byType(AppContentCard), findsWidgets);
    expect(find.text('Codec: '), findsOneWidget);
    expect(find.byType(SettingsFormPopUp), findsNothing);
    expect(tester.takeException(), isNull);
  });

  group('hi-res report', () {
    final result = HiResCheckResult.fromJson({
      'supported': true,
      'verdict': 'standard_definition',
      'declared_sample_rate': 44100,
      'declared_bit_depth': 16,
      'effective_bit_depth': 16,
      'cutoff_frequency_hz': 21000.0,
      'total_duration_s': 185.2,
      'report': {
        'grade': 'lossy',
        'integrity': {'status': 'verified'},
        'bit_depth': {'status': 'full', 'resolution_bits': 16.0},
        'bandwidth': {'lowpass_class': 'none'},
        'lossy': {
          'status': 'found',
          'family': 'mp3',
          'frame_samples': 576,
          'score': 97.3,
          'ratio': 16.8,
          'found_score': 15.0,
        },
        'spectrum': {
          'step_hz': 137.8,
          'db': [for (var i = 0; i < 160; i++) -i * 0.6],
        },
      },
    });

    Future<void> showReport(WidgetTester tester) {
      tester.view.physicalSize = const Size(700, 1600);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      return tester.pumpWidget(
        _app(HiResReportView(result: result, report: result.report!)),
      );
    }

    testWidgets('a phone keeps its large outcome and divided sections', (
      tester,
    ) async {
      await showReport(tester);

      final outcome = tester.widget<Text>(find.text('Made from a lossy file'));
      expect(outcome.style?.fontSize, 17);
      expect(find.byType(Divider), findsWidgets);
    });
  });
}
