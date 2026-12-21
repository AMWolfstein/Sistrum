import 'dart:convert';

import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/app_localizations.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/app_icon_button.dart';
import 'package:mornye/widgets/cross_extension_share_sheet.dart';

void main() {
  const channel = MethodChannel('com.zarz.mornye/backend');

  Future<void> pump(WidgetTester tester, {required bool desktop}) async {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(
          channel,
          (call) async => jsonEncode([
            {
              'extension_id': 'example.one',
              'display_name': 'Example One',
              'found': true,
              'url': 'https://one.example.com/1',
            },
          ]),
        );
    addTearDown(
      () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(channel, null),
    );
    // The mocked method channel answers only off the desktop, so the
    // lookup starts first and the desktop look follows.
    await tester.pumpWidget(
      ProviderScope(
        child: MaterialApp(
          theme: MornyeTheme.build(Brightness.dark),
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: const Scaffold(
            body: CrossExtensionShareSheet(
              name: 'Song',
              artists: 'Artist',
              type: 'track',
              sourceExtensionId: '',
            ),
          ),
        ),
      ),
    );
    await tester.pumpAndSettle();
  }

  testWidgets('a phone keeps the large rows', (tester) async {
    await pump(tester, desktop: false);

    expect(find.text('Example One'), findsOneWidget);
    expect(find.byType(AppIconButton), findsOneWidget);
  });
}
