import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/batch_convert_sheet.dart';
import 'package:mornye/widgets/desktop/desktop_push_button.dart';
import 'package:mornye/widgets/mornye_chrome.dart';
import 'package:mornye/widgets/settings_form_choice.dart';

Future<void> _pump(
  WidgetTester tester, {
  void Function(String format, String bitrate, bool keepOriginal)? onConvert,
}) async {
  await tester.binding.setSurfaceSize(const Size(720, 1000));
  addTearDown(() => tester.binding.setSurfaceSize(null));
  await tester.pumpWidget(
    ProviderScope(
      child: MaterialApp(
        theme: MornyeTheme.build(Brightness.light),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: Scaffold(
          body: BatchConvertSheet(
            formats: const ['FLAC', 'MP3'],
            title: 'Convert tracks',
            confirmLabel: 'Convert now',
            sourceBitDepth: 24,
            sourceSampleRate: 96000,
            onConvert: (format, bitrate, _, _, keepOriginal) =>
                onConvert?.call(format, bitrate, keepOriginal),
          ),
        ),
      ),
    ),
  );
  await tester.pumpAndSettle();
}

void main() {
  testWidgets('a Mornye phone keeps its chips and wide button', (tester) async {
    await _pump(tester);

    expect(find.byType(MornyeFilterChip), findsWidgets);
    expect(find.byType(SettingsFormPopUp), findsNothing);
    expect(find.byType(DesktopPushButton), findsNothing);
  });
}
