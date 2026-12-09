import 'dart:async';

import 'package:material_ui/material_ui.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/l10n/app_localizations.dart';
import 'package:sistrum/services/cast_output.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/audio_output_button.dart';
import 'package:sistrum/widgets/sistrum_chrome.dart';
import 'package:sistrum/widgets/output_waves_glyph.dart';

import 'support/tooltip_finder.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('com.amwolfstein.sistrum/audio_output');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  Widget app({
    ValueChanged<bool>? onChanged,
    Color? background,
    CastOutput? output,
    ThemeData? theme,
  }) => MaterialApp(
    theme: theme,
    localizationsDelegates: AppLocalizations.localizationsDelegates,
    supportedLocales: AppLocalizations.supportedLocales,
    home: Scaffold(
      body: Center(
        child: AudioOutputButton(
          onPickerChanged: onChanged,
          backgroundColor: background,
          width: 56,
          output: output,
        ),
      ),
    ),
  );

  setUp(() {
    messenger.setMockMethodCallHandler(
      const MethodChannel('com.amwolfstein.sistrum/local_network'),
      (call) async => call.method == 'isGranted' || call.method == 'request',
    );
  });

  tearDown(() {
    messenger.setMockMethodCallHandler(channel, null);
    messenger.setMockMethodCallHandler(
      const MethodChannel('com.amwolfstein.sistrum/local_network'),
      null,
    );
    messenger.setMockMethodCallHandler(SystemChannels.platform_views, null);
  });
  testWidgets('a button removed under its sheet still reports it closed', (
    tester,
  ) async {
    final shown = ValueNotifier(true);
    addTearDown(shown.dispose);
    final visibility = <bool>[];
    await tester.pumpWidget(
      MaterialApp(
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: Scaffold(
          body: ValueListenableBuilder<bool>(
            valueListenable: shown,
            builder: (context, value, _) => value
                ? AudioOutputButton(onPickerChanged: visibility.add, width: 56)
                : const SizedBox.shrink(),
          ),
        ),
      ),
    );
    await tester.tap(findByTooltip('Audio Output'));
    await tester.pumpAndSettle();
    expect(visibility, [true]);

    // A rotation swaps the layout the button sits in.
    shown.value = false;
    await tester.pump();
    expect(find.byType(AudioOutputButton), findsNothing);
    tester.state<NavigatorState>(find.byType(Navigator)).pop();
    await tester.pumpAndSettle();

    expect(visibility, [true, false]);
  });

  testWidgets('opens native output picker once and reports failure visibly', (
    tester,
  ) async {
    final completion = Completer<bool>();
    var requests = 0;
    final visibility = <bool>[];
    messenger.setMockMethodCallHandler(channel, (call) {
      expect(call.method, 'show');
      requests++;
      return completion.future;
    });
    await tester.pumpWidget(app(onChanged: visibility.add));
    await tester.tap(findByTooltip('Audio Output'));
    await tester.pumpAndSettle();
    expect(find.text('Cast to TV'), findsOneWidget);
    expect(
      find.text('Google Cast devices on the same Wi-Fi network'),
      findsOneWidget,
    );
    expect(find.text('Other TVs and speakers'), findsOneWidget);
    expect(
      find.text('DLNA and FCast devices on the same Wi-Fi network'),
      findsOneWidget,
    );
    await tester.tap(find.text('This device and Bluetooth'));
    await tester.pumpAndSettle();
    expect(requests, 1);
    expect(visibility, [true]);
    completion.complete(false);
    await tester.pumpAndSettle();
    expect(visibility, [true, false]);
    expect(find.text('Unable to open audio output settings.'), findsOneWidget);
  });

  testWidgets('Android draws the pointer under rings in Sistrum and the '
      'speakers in Material, on the button and its sheet row', (tester) async {
    for (final sistrum in [false, true]) {
      await tester.pumpWidget(
        ProviderScope(
          key: ValueKey(sistrum),
          child: app(
            theme: sistrum ? SistrumTheme.build(Brightness.light) : null,
          ),
        ),
      );
      final rings = find.byType(OutputWavesGlyph);
      expect(rings, sistrum ? findsOneWidget : findsNothing);
      await tester.tap(findByTooltip('Audio Output'));
      await tester.pumpAndSettle();
      // The row keeps Android's own words.
      expect(find.text('This device and Bluetooth'), findsOneWidget);
      expect(rings, sistrum ? findsNWidgets(2) : findsNothing);
      if (sistrum) {
        // The row's glyph is the size and accent of the rows' other icons.
        final row = tester.widget<OutputWavesGlyph>(rings.last);
        final theme = Theme.of(tester.element(rings.last));
        expect(row.size, 24);
        expect(row.color, theme.colorScheme.primary);
      }
      await tester.pumpWidget(const SizedBox());
      await tester.pumpAndSettle();
    }
  });

  testWidgets('a failed picker shows the Sistrum message look', (tester) async {
    messenger.setMockMethodCallHandler(channel, (_) async => false);
    await tester.pumpWidget(
      ProviderScope(child: app(theme: SistrumTheme.build(Brightness.light))),
    );
    await tester.tap(findByTooltip('Audio Output'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('This device and Bluetooth'));
    await tester.pumpAndSettle();
    final message = find.text('Unable to open audio output settings.');
    expect(message, findsOneWidget);
    expect(
      find.ancestor(of: message, matching: find.byType(SistrumGlassPanel)),
      findsOneWidget,
    );
  });

  group('Android cast rows', () {
    const castChannel = MethodChannel('android-cast-test');
    late StreamController<Object?> events;
    late List<MethodCall> calls;
    late CastOutput output;

    setUp(() {
      events = StreamController<Object?>.broadcast(sync: true);
      calls = [];
      messenger.setMockMethodCallHandler(castChannel, (call) async {
        calls.add(call);
        if (call.method == 'disconnect') events.add({'connected': false});
        return call.method == 'state' ? {'connected': false} : null;
      });
      output = CastOutput(channel: castChannel, events: events.stream);
    });
    tearDown(() async {
      output.dispose();
      await events.close();
      messenger.setMockMethodCallHandler(castChannel, null);
    });

    Future<void> openSheet(WidgetTester tester) async {
      await tester.pumpWidget(app(output: output));
      await tester.tap(findByTooltip('Audio Output'));
      await tester.pumpAndSettle();
    }

    Finder row(String key, String text) => find.descendant(
      of: find.byKey(ValueKey(key)),
      matching: find.text(text),
    );

    testWidgets('the other row opens the app list without Google Cast', (
      tester,
    ) async {
      await openSheet(tester);
      await tester.tap(find.text('Other TVs and speakers'));
      await tester.pump();
      await tester.pump(const Duration(milliseconds: 500));
      expect(calls.map((call) => call.method), isNot(contains('show')));
      final discover = calls.lastWhere((call) => call.method == 'discover');
      expect(discover.arguments, {
        'on': true,
        'kinds': ['dlna', 'fcast', 'roku'],
      });
      expect(find.text('Looking for DLNA and FCast devices…'), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    });

    testWidgets('a session of another kind is named on its own row and stops', (
      tester,
    ) async {
      await output.initialize();
      events.add({
        'connected': true,
        'deviceId': 'dlna:uuid-1',
        'deviceName': 'Kitchen',
        'host': '192.0.2.40',
        'kind': 'dlna',
      });
      await openSheet(tester);
      expect(row('audio-output-cast', 'Cast to TV'), findsOneWidget);
      expect(row('audio-output-cast-other', 'Kitchen'), findsOneWidget);
      expect(find.text('Other TVs and speakers'), findsNothing);
      expect(
        find.descendant(
          of: find.byKey(const ValueKey('audio-output-cast-other')),
          matching: find.byIcon(Icons.cast_connected),
        ),
        findsOneWidget,
      );
      await tester.tap(find.text('Stop casting'));
      await tester.pumpAndSettle();
      expect(calls.last.method, 'disconnect');
      expect(output.connected, isFalse);
      expect(find.byType(SnackBar), findsNothing);
    });

    testWidgets('a stop that fails names no Google service', (tester) async {
      await output.initialize();
      events.add({
        'connected': true,
        'deviceId': 'fcast:den',
        'deviceName': 'Den',
        'host': '192.0.2.41',
        'kind': 'fcast',
      });
      messenger.setMockMethodCallHandler(castChannel, (call) async {
        if (call.method == 'disconnect') {
          throw PlatformException(code: 'CAST_UNAVAILABLE');
        }
        return null;
      });
      await openSheet(tester);
      await tester.tap(find.text('Stop casting'));
      await tester.pumpAndSettle();
      expect(
        find.text('Unable to reach cast devices. Check local network access.'),
        findsOneWidget,
      );
    });

    testWidgets('a Google Cast session is named on the Cast row', (
      tester,
    ) async {
      await output.initialize();
      events.add({
        'connected': true,
        'deviceId': 'tv-1',
        'deviceName': 'Living Room',
        'host': '192.0.2.10',
      });
      await openSheet(tester);
      expect(row('audio-output-cast', 'Living Room'), findsOneWidget);
      expect(
        row('audio-output-cast-other', 'Other TVs and speakers'),
        findsOneWidget,
      );
      expect(find.byKey(const ValueKey('audio-output-stop')), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    });
  });

  testWidgets('successful native request has no error and disposal is safe', (
    tester,
  ) async {
    messenger.setMockMethodCallHandler(channel, (_) async => true);
    await tester.pumpWidget(app());
    await tester.tap(findByTooltip('Audio Output'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('This device and Bluetooth'));
    await tester.pumpAndSettle();
    expect(find.byType(SnackBar), findsNothing);

    final completion = Completer<bool>();
    messenger.setMockMethodCallHandler(channel, (_) => completion.future);
    await tester.tap(findByTooltip('Audio Output'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('This device and Bluetooth'));
    await tester.pumpAndSettle();
    await tester.pumpWidget(const SizedBox());
    completion.complete(false);
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull);
  });

  testWidgets('a filled button is a pill as wide as asked and still opens', (
    tester,
  ) async {
    var requests = 0;
    messenger.setMockMethodCallHandler(channel, (_) async {
      requests++;
      return true;
    });
    messenger.setMockMethodCallHandler(
      SystemChannels.platform_views,
      (_) async => null,
    );
    await tester.pumpWidget(app(background: Colors.grey));
    await tester.pumpAndSettle();
    expect(tester.getSize(find.byType(AudioOutputButton)), const Size(56, 48));
    await tester.tap(findByTooltip('Audio Output'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('This device and Bluetooth'));
    await tester.pumpAndSettle();
    expect(requests, 1);
    await tester.pumpWidget(const SizedBox());
  });
}
