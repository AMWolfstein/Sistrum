import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/providers/settings_provider.dart';
import 'package:mornye/screens/setup_screen.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/app_progress_indicator.dart';
import 'package:permission_handler/permission_handler.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'support/fixed_settings.dart';

class _Settings extends FixedSettingsNotifier {
  @override
  Future<void> ensureLoaded() async {}
}

void main() {
  final messenger =
      TestWidgetsFlutterBinding.ensureInitialized().defaultBinaryMessenger;
  const device = MethodChannel('dev.fluttercommunity.plus/device_info');
  const permissions = MethodChannel('flutter.baseflow.com/permissions/methods');
  const backend = MethodChannel('com.zarz.mornye/backend');

  setUp(() {
    SharedPreferences.setMockInitialValues({});
    messenger.setMockMethodCallHandler(permissions, (call) async {
      if (call.method == 'checkPermissionStatus') {
        return PermissionStatus.granted.index;
      }
      if (call.method == 'requestPermissions') {
        return {
          for (final p in (call.arguments as List).cast<int>())
            p: PermissionStatus.granted.index,
        };
      }
      return null;
    });
    messenger.setMockMethodCallHandler(
      device,
      (_) async => {
        'version': {'sdkInt': 30, 'release': '11', 'codename': 'REL'},
        for (final key in [
          'board',
          'bootloader',
          'brand',
          'device',
          'display',
          'fingerprint',
          'hardware',
          'host',
          'id',
          'manufacturer',
          'model',
          'product',
          'tags',
          'type',
        ])
          key: 'test',
        'isPhysicalDevice': false,
        'time': 0,
        'isLowRamDevice': false,
        'freeDiskSize': 1000,
        'totalDiskSize': 2000,
        'physicalRamSize': 8000,
        'availableRamSize': 4000,
      },
    );
    messenger.setMockMethodCallHandler(backend, (_) async => null);
  });

  tearDown(() {
    for (final channel in [device, permissions, backend]) {
      messenger.setMockMethodCallHandler(channel, null);
    }
  });

  testWidgets('phone setup keeps its wizard in the Mornye style', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(400, 900);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      ProviderScope(
        overrides: [settingsProvider.overrideWith(_Settings.new)],
        child: MaterialApp(
          theme: MornyeTheme.build(Brightness.dark),
          locale: const Locale('en'),
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: const SetupScreen(),
        ),
      ),
    );
    await tester.pumpAndSettle();
    expect(find.text('1/4'), findsOneWidget);
    expect(find.byType(AppProgressIndicator), findsOneWidget);
    expect(find.text('Back'), findsNothing);
  });
}
