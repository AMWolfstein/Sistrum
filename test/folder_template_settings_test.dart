import 'package:sistrum/services/library_reorganizer.dart';
import 'dart:convert';

import 'package:flutter/rendering.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/models/settings.dart';
import 'package:sistrum/providers/settings_provider.dart';
import 'package:sistrum/screens/settings/files_settings_page.dart';
import 'package:sistrum/theme/app_theme.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/utils/settings_search_catalog.dart';
import 'package:sistrum/widgets/app_alert_dialog.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'support/fixed_settings.dart';

Object? _result(String method, Object? args) {
  if (method != 'buildFilename') return null;
  final template = (args as Map)['template'];
  return switch (template) {
    '{artist}' => 'Example Artist',
    '{date} - {album}' => '2026-05-04 - Example Album',
    _ => 'Example Album',
  };
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  setUp(() => SharedPreferences.setMockInitialValues({}));

  test(
    'custom setting persists and older settings retain the preset',
    () async {
      final old = AppSettings.fromJson({'folderOrganization': 'artist_album'});
      expect(old.folderOrganization, 'artist_album');
      expect(old.folderPathTemplate, '{artist}/{album}');
      final container = ProviderContainer(
        overrides: [
          settingsProvider.overrideWith(
            () =>
                FixedSettingsNotifier(const AppSettings(separateSingles: true)),
          ),
        ],
      );
      addTearDown(container.dispose);
      final notifier = container.read(settingsProvider.notifier);
      notifier.setFolderPathTemplate(' {artist}/{date} - {album} ');
      final settings = container.read(settingsProvider);
      expect(settings.folderOrganization, 'custom');
      expect(settings.separateSingles, isFalse);
      expect(
        AppSettings.fromJson(settings.toJson()).folderPathTemplate,
        '{artist}/{date} - {album}',
      );
      notifier.setFolderPathTemplate('../{album}');
      expect(container.read(settingsProvider), same(settings));
      await pumpEventQueue();
      final saved =
          jsonDecode(
                (await SharedPreferences.getInstance()).getString(
                  'app_settings',
                )!,
              )
              as Map<String, dynamic>;
      expect(
        AppSettings.fromJson(saved).folderPathTemplate,
        settings.folderPathTemplate,
      );
    },
  );

  for (final sistrum in [false, true]) {
    testWidgets(
      '${sistrum ? 'Sistrum' : 'Material'} edits, validates and previews folder templates',
      (tester) async {
        tester.view.physicalSize = const Size(430, 932);
        tester.view.devicePixelRatio = 1;
        addTearDown(tester.view.reset);
        const channel = MethodChannel('com.amwolfstein.sistrum/backend');
        final messenger = tester.binding.defaultBinaryMessenger;
        messenger.setMockMethodCallHandler(
          channel,
          (call) async => _result(call.method, call.arguments),
        );
        addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
        final container = ProviderContainer(
          overrides: [settingsProvider.overrideWith(FixedSettingsNotifier.new)],
        );
        addTearDown(container.dispose);
        await tester.pumpWidget(
          UncontrolledProviderScope(
            container: container,
            child: MaterialApp(
              theme: sistrum
                  ? SistrumTheme.build(Brightness.light)
                  : AppTheme.light(),
              localizationsDelegates: AppLocalizations.localizationsDelegates,
              supportedLocales: AppLocalizations.supportedLocales,
              home: const FilesSettingsPage(),
            ),
          ),
        );
        await tester.pumpAndSettle();
        // On a phone the row is below the part of the list that is built.
        await tester.scrollUntilVisible(
          find.text('Custom Folder Structure'),
          200,
          scrollable: find.byType(Scrollable).first,
        );
        await tester.pumpAndSettle();
        await tester.tap(find.text('Custom Folder Structure'));
        await tester.pumpAndSettle();
        final input = find.byType(EditableText);
        await tester.enterText(input, '../{album}');
        await tester.pumpAndSettle();
        final save = find.widgetWithText(AppDialogAction, 'Save');
        expect(tester.widget<AppDialogAction>(save).onPressed, isNull);
        expect(
          find.textContaining('Enter a relative folder path'),
          findsOneWidget,
        );

        await tester.enterText(input, '{artist}/{date} - {album}');
        await tester.pump(const Duration(milliseconds: 250));
        await tester.pumpAndSettle();
        expect(
          find.text('Example Artist/2026-05-04 - Example Album'),
          findsOneWidget,
        );
        await tester.ensureVisible(save);
        await tester.pumpAndSettle();
        await tester.tap(save);
        await tester.pumpAndSettle();
        expect(
          container.read(settingsProvider).folderPathTemplate,
          '{artist}/{date} - {album}',
        );
        expect(container.read(settingsProvider).folderOrganization, 'custom');
        expect(tester.takeException(), isNull);
        await tester.pumpWidget(const SizedBox());
        await tester.pumpAndSettle();
      },
    );
  }

  testWidgets('Remove Empty Folders starts on, turns off and is '
      'searchable', (tester) async {
    tester.view.physicalSize = const Size(430, 932);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    const channel = MethodChannel('com.amwolfstein.sistrum/backend');
    final messenger = tester.binding.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(
      channel,
      (call) async => _result(call.method, call.arguments),
    );
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    final container = ProviderContainer(
      overrides: [settingsProvider.overrideWith(FixedSettingsNotifier.new)],
    );
    addTearDown(container.dispose);
    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp(
          theme: AppTheme.light(),
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: const FilesSettingsPage(),
        ),
      ),
    );
    await tester.pumpAndSettle();
    final row = find.byKey(const ValueKey('remove-empty-folders'));
    await tester.scrollUntilVisible(
      row,
      300,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.pumpAndSettle();
    expect(container.read(settingsProvider).removeEmptyFolders, isTrue);

    await tester.tap(row);
    await tester.pumpAndSettle();
    expect(container.read(settingsProvider).removeEmptyFolders, isFalse);

    final l10n = AppLocalizations.of(
      tester.element(find.byType(FilesSettingsPage)),
    );
    expect(
      SettingsSearchCatalog(
        l10n,
      ).files.any((entry) => entry.title == l10n.removeEmptyFoldersTitle),
      isTrue,
    );
    await tester.pumpWidget(const SizedBox());
    await tester.pumpAndSettle();
  });

  test('a cancelled reorganize says it stopped', () {
    final l10n = lookupAppLocalizations(const Locale('en'));
    expect(
      reorganizeLibraryResultMessage(
        l10n,
        const LibraryReorganizationResult(moved: 3, cancelled: true),
        10,
      ),
      'Stopped after moving 3 of 10 files',
    );
    expect(
      reorganizeLibraryResultMessage(
        l10n,
        const LibraryReorganizationResult(moved: 0, failed: 1, cancelled: true),
        1,
      ),
      'Stopped after moving 0 of 1 file · 1 failed',
    );
    expect(
      reorganizeLibraryResultMessage(
        l10n,
        const LibraryReorganizationResult(moved: 10),
        10,
      ),
      'Moved 10 of 10 files',
    );
  });

  testWidgets('folder organization examples follow the app language', (
    tester,
  ) async {
    tester.view.physicalSize = const Size(430, 932);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    final container = ProviderContainer(
      overrides: [settingsProvider.overrideWith(FixedSettingsNotifier.new)],
    );
    addTearDown(container.dispose);
    await tester.pumpWidget(
      UncontrolledProviderScope(
        container: container,
        child: MaterialApp(
          theme: AppTheme.light(),
          locale: const Locale('en'),
          localizationsDelegates: appLocalizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: const FilesSettingsPage(),
        ),
      ),
    );
    await tester.pumpAndSettle();
    // The section and its row share the title; the row comes second.
    final row = find.text('Folder Organization');
    while (row.hitTestable().evaluate().length < 2) {
      await tester.drag(find.byType(Scrollable).first, const Offset(0, -200));
      await tester.pumpAndSettle();
    }
    await tester.tap(row.last);
    await tester.pumpAndSettle();
    expect(find.text('Sistrum/Artist Name/Track.flac'), findsOneWidget);
    expect(find.text('Sistrum/Album Name/Track.flac'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
    await tester.pumpAndSettle();
  });

  for (final sistrum in [false, true]) {
    testWidgets('${sistrum ? 'Sistrum' : 'Material'} refuses an empty filename '
        'format or an unknown tag', (tester) async {
      tester.view.physicalSize = const Size(430, 932);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.reset);
      final container = ProviderContainer(
        overrides: [settingsProvider.overrideWith(FixedSettingsNotifier.new)],
      );
      addTearDown(container.dispose);
      await tester.pumpWidget(
        UncontrolledProviderScope(
          container: container,
          child: MaterialApp(
            theme: sistrum
                ? SistrumTheme.build(Brightness.light)
                : AppTheme.light(),
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            home: const FilesSettingsPage(),
          ),
        ),
      );
      await tester.pumpAndSettle();
      await tester.tap(find.text('Filename Format'));
      await tester.pumpAndSettle();
      final input = find.byType(EditableText);
      final save = find.widgetWithText(AppDialogAction, 'Save');
      final error = find.textContaining('Enter a filename using the tags');

      for (final format in ['  ', '{artsit} - {title}', '{title} - {album']) {
        await tester.enterText(input, format);
        await tester.pumpAndSettle();
        expect(tester.widget<AppDialogAction>(save).onPressed, isNull);
        expect(error, findsOneWidget);
        // The whole reason shows, not one line ending in an ellipsis.
        expect(
          tester.renderObject<RenderParagraph>(error).didExceedMaxLines,
          isFalse,
        );
      }

      await tester.enterText(input, '{track:02} - {title} ({date:%Y})');
      await tester.pumpAndSettle();
      expect(error, findsNothing);
      await tester.ensureVisible(save);
      await tester.pumpAndSettle();
      await tester.tap(save);
      await tester.pumpAndSettle();
      expect(
        container.read(settingsProvider).filenameFormat,
        '{track:02} - {title} ({date:%Y})',
      );
      await tester.pumpWidget(const SizedBox());
      await tester.pumpAndSettle();
    });
  }
}
