import 'package:flutter/foundation.dart' show SynchronousFuture;
import 'package:material_ui/material_ui.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/l10n/app_localizations_en.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/screens/settings/donate_page.dart';
import 'package:mornye/services/app_remote_config_service.dart';

class _FixtureLocalizations extends AppLocalizationsEn {
  @override
  String donateAddressCopied(String name) => 'Fixture copied $name';
}

class _FixtureDelegate extends LocalizationsDelegate<AppLocalizations> {
  const _FixtureDelegate();

  @override
  bool isSupported(Locale locale) => true;

  @override
  Future<AppLocalizations> load(Locale locale) =>
      SynchronousFuture(_FixtureLocalizations());

  @override
  bool shouldReload(covariant LocalizationsDelegate<AppLocalizations> old) =>
      false;
}

final _fixtureDelegates = <LocalizationsDelegate<dynamic>>[
  const _FixtureDelegate(),
  ...appLocalizationsDelegates.where((d) => d != AppLocalizations.delegate),
];

/// Keeps the built-in methods: no cache, no network.
class _OfflineConfig extends AppRemoteConfigService {
  @override
  Future<RemoteConfigSnapshot?> readCachedConfig() async => null;

  @override
  Future<RemoteConfigSnapshot?> fetchConfigSnapshot({String? locale}) async =>
      null;
}

void main() {
  const browser = MethodChannel('plugins.flutter.io/url_launcher');
  final l10n = lookupAppLocalizations(const Locale('en'));

  tearDown(
    () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(browser, null),
  );

  testWidgets('a link that cannot open says so', (tester) async {
    final opened = <Object?>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(browser, (call) async {
          if (call.method == 'canLaunch') return false;
          opened.add(call.method);
          return false;
        });
    tester.view.physicalSize = const Size(800, 2400);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      MaterialApp(
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: DonatePage(remoteConfigService: _OfflineConfig()),
      ),
    );
    await tester.pump();

    final method = DonateConfig.fallback().methods.firstWhere(
      (method) => !method.isWallet && (method.url ?? '').isNotEmpty,
    );
    final row = find.text(method.title);
    await tester.ensureVisible(row);
    await tester.pump();
    await tester.tap(row);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));

    expect(opened, isNotEmpty);
    expect(find.text(l10n.announcementUnableToOpenLink), findsOneWidget);
  });

  testWidgets('a copied address says so in the app language', (tester) async {
    final copied = <String>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(SystemChannels.platform, (call) async {
          if (call.method == 'Clipboard.setData') {
            copied.add((call.arguments as Map)['text'] as String);
          }
          return null;
        });
    addTearDown(
      () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(SystemChannels.platform, null),
    );
    tester.view.physicalSize = const Size(800, 2400);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      MaterialApp(
        locale: const Locale('fr'),
        localizationsDelegates: appLocalizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: DonatePage(remoteConfigService: _OfflineConfig()),
      ),
    );
    await tester.pump();

    final method = DonateConfig.fallback().methods.firstWhere(
      (method) => method.isWallet,
    );
    final row = find.text(method.title);
    await tester.ensureVisible(row);
    await tester.pump();
    await tester.tap(row);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));

    expect(copied, [method.walletAddress]);
    final fr = lookupAppLocalizations(const Locale('fr'));
    expect(
      fr.donateAddressCopied(method.title),
      '${method.title} address copied',
    );
    expect(find.text(fr.donateAddressCopied(method.title)), findsOneWidget);
  });

  testWidgets('a copied address uses the supplied localization', (
    tester,
  ) async {
    final copied = <String>[];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(SystemChannels.platform, (call) async {
          if (call.method == 'Clipboard.setData') {
            copied.add((call.arguments as Map)['text'] as String);
          }
          return null;
        });
    addTearDown(
      () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(SystemChannels.platform, null),
    );
    tester.view.physicalSize = const Size(800, 2400);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(
      MaterialApp(
        locale: const Locale('fr'),
        localizationsDelegates: _fixtureDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: DonatePage(remoteConfigService: _OfflineConfig()),
      ),
    );
    await tester.pump();

    final method = DonateConfig.fallback().methods.firstWhere(
      (method) => method.isWallet,
    );
    final row = find.text(method.title);
    await tester.ensureVisible(row);
    await tester.pump();
    await tester.tap(row);
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 500));

    expect(copied, [method.walletAddress]);
    expect(find.text('Fixture copied ${method.title}'), findsOneWidget);
    expect(find.text('${method.title} address copied'), findsNothing);
    expect(tester.takeException(), isNull);
  });
}
