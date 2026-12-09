import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:archive/archive_io.dart';
import 'package:file_picker/file_picker.dart';
import 'package:flutter/services.dart';
import 'package:path/path.dart' as p;
import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/l10n/app_localizations.dart';
import 'package:sistrum/models/settings.dart';
import 'package:sistrum/providers/audiobook_provider.dart';
import 'package:sistrum/providers/download_history_provider.dart';
import 'package:sistrum/providers/podcast_provider.dart';
import 'package:sistrum/providers/radio_provider.dart';
import 'package:sistrum/providers/settings_provider.dart';
import 'package:sistrum/screens/settings/backup_restore_page.dart';
import 'package:sistrum/services/backup_service.dart';
import 'package:sistrum/widgets/app_loading_indicator.dart';
import 'package:sistrum/widgets/settings_group.dart';
import 'package:share_plus/share_plus.dart' show XFile;

import 'support/fixed_settings.dart';
import 'support/native_backup_fixture.dart';

class _BackupFilePicker extends FilePickerPlatform {
  bool opened = false;

  @override
  Future<PlatformFile?> pickFile({
    String? dialogTitle,
    String? initialDirectory,
    FileType type = FileType.any,
    List<String>? allowedExtensions,
    dynamic Function(FilePickerStatus)? onFileLoading,
    int compressionQuality = 0,
    AndroidOptions androidOptions = const AndroidOptions(),
    DarwinOptions darwinOptions = const DarwinOptions(),
    WindowsOptions windowsOptions = const WindowsOptions(),
    LinuxOptions linuxOptions = const LinuxOptions(),
    WebOptions webOptions = const WebOptions(),
  }) async {
    opened = true;
    // A custom JSON/SFLB filter becomes JSON-only on Android because SFLB
    // has no system MIME mapping.
    expect(type, FileType.any);
    expect(allowedExtensions, isNull);
    return null;
  }
}

/// Serves one JSON backup holding [data], read from memory.
class _BackupBytesPicker extends FilePickerPlatform {
  _BackupBytesPicker(this.data, {this.readGate});

  final Map<String, Object> data;

  /// Holds the file's read until it completes.
  final Future<void>? readGate;
  int opened = 0;

  @override
  Future<PlatformFile?> pickFile({
    String? dialogTitle,
    String? initialDirectory,
    FileType type = FileType.any,
    List<String>? allowedExtensions,
    dynamic Function(FilePickerStatus)? onFileLoading,
    int compressionQuality = 0,
    AndroidOptions androidOptions = const AndroidOptions(),
    DarwinOptions darwinOptions = const DarwinOptions(),
    WindowsOptions windowsOptions = const WindowsOptions(),
    LinuxOptions linuxOptions = const LinuxOptions(),
    WebOptions webOptions = const WebOptions(),
  }) async {
    final bytes = utf8.encode(
      jsonEncode({
        'magic': BackupService.magic,
        'format_version': BackupService.formatVersion,
        'data': data,
      }),
    );
    opened++;
    return _MemoryFile(Uint8List.fromList(bytes), readGate: readGate);
  }
}

/// A picked file with no local path, as some document providers give.
base class _MemoryFile extends PlatformFile {
  _MemoryFile(this.bytes, {this.readGate});

  final Uint8List bytes;
  final Future<void>? readGate;

  @override
  String get name => 'backup.json';

  @override
  Uri get uri => Uri.parse('memory:backup.json');

  @override
  XFile get xFile => throw UnimplementedError();

  @override
  int? lengthSync() => bytes.length;

  @override
  Future<int?> length() async => bytes.length;

  @override
  Future<Uint8List> readAsBytes() async {
    await readGate;
    return bytes;
  }

  @override
  Stream<Uint8List> readAsByteStream() => Stream.value(bytes);
}

var _settingsRestores = 0;

class _Settings extends FixedSettingsNotifier {
  @override
  Future<void> restoreFromBackup(Map<String, dynamic> json) async {
    _settingsRestores++;
  }
}

/// Picks one real file, so [BackupService.parseFile] reads a backup archive.
class _BackupPathPicker extends FilePickerPlatform {
  _BackupPathPicker(this.path);

  final String path;

  @override
  Future<PlatformFile?> pickFile({
    String? dialogTitle,
    String? initialDirectory,
    FileType type = FileType.any,
    List<String>? allowedExtensions,
    dynamic Function(FilePickerStatus)? onFileLoading,
    int compressionQuality = 0,
    AndroidOptions androidOptions = const AndroidOptions(),
    DarwinOptions darwinOptions = const DarwinOptions(),
    WindowsOptions windowsOptions = const WindowsOptions(),
    LinuxOptions linuxOptions = const LinuxOptions(),
    WebOptions webOptions = const WebOptions(),
  }) async => _PathFile(path);
}

base class _PathFile extends PlatformFile {
  _PathFile(this.path);

  @override
  final String path;

  @override
  String get name => p.basename(path);

  @override
  Uri get uri => Uri.file(path);

  @override
  XFile get xFile => XFile(path);

  @override
  int? lengthSync() => File(path).lengthSync();

  @override
  Future<int?> length() async => File(path).length();

  @override
  Future<Uint8List> readAsBytes() => File(path).readAsBytes();

  @override
  Stream<Uint8List> readAsByteStream() =>
      File(path).openRead().map(Uint8List.fromList);
}

class _FailingHistory extends DownloadHistoryNotifier {
  @override
  DownloadHistoryState build() => DownloadHistoryState();

  @override
  Future<void> restoreFromBackupOperation(Future<void> Function() restore) =>
      Future.error(StateError('history write failed'));
}

class _Radio extends RadioNotifier {
  _Radio(this.restored);

  final List<String> restored;

  @override
  RadioState build() => RadioState(isLoaded: true);

  @override
  Future<void> restoreFromBackup(Map<String, dynamic> json) async =>
      restored.add('radio');
}

class _ThrowingRadio extends RadioNotifier {
  @override
  RadioState build() => RadioState(isLoaded: true);

  @override
  Future<void> restoreFromBackup(Map<String, dynamic> json) =>
      Future.error(StateError('radio write failed'));
}

class _Podcasts extends PodcastsNotifier {
  _Podcasts(this.restored);

  final List<String> restored;

  @override
  PodcastsState build() => const PodcastsState(isLoaded: true);

  @override
  Future<int> restoreFromBackup(Object? json) async {
    restored.add('podcasts');
    return 2;
  }
}

class _Audiobooks extends AudiobooksNotifier {
  _Audiobooks(this.restored);

  final List<String> restored;

  @override
  AudiobooksState build() => AudiobooksState(isLoaded: true);

  @override
  Future<void> restoreFromBackup(Object json) async =>
      restored.add('audiobooks');
}

void main() {
  testWidgets(
    'settings-only preset and empty selection update export controls',
    (tester) async {
      await tester.pumpWidget(
        const ProviderScope(
          child: MaterialApp(
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            home: BackupRestorePage(),
          ),
        ),
      );
      await tester.tap(find.text('Settings only'));
      await tester.pumpAndSettle();
      final switches = tester
          .widgetList<SettingsSwitchItem>(find.byType(SettingsSwitchItem))
          .toList();
      // Settings, history, collections, listening, learning, extensions,
      // secrets.
      expect(switches.map((item) => item.value), [
        true,
        false,
        false,
        false,
        false,
        false,
        false,
      ]);
      expect(switches.last.onChanged, isNull);
      // The greyed credentials switch names the switch it depends on.
      expect(
        switches.last.subtitle,
        endsWith('\n\nUsed only while Extensions and their settings is on.'),
      );
      switches.first.onChanged!(false);
      await tester.pumpAndSettle();
      final export = tester
          .widgetList<SettingsItem>(find.byType(SettingsItem))
          .firstWhere((item) => item.icon == Icons.ios_share);
      expect(export.onTap, isNull);
      expect(
        export.subtitle,
        'Select at least one category to create a backup.',
      );
      // Greyed like every other row that cannot be used.
      expect(
        tester
            .widget<Opacity>(
              find
                  .ancestor(
                    of: find.byKey(const ValueKey('backup-create')),
                    matching: find.byType(Opacity),
                  )
                  .first,
            )
            .opacity,
        0.5,
      );
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('restore does not exclude backups with an unknown MIME type', (
    tester,
  ) async {
    final original = FilePickerPlatform.instance;
    final picker = _BackupFilePicker();
    FilePickerPlatform.instance = picker;
    addTearDown(() => FilePickerPlatform.instance = original);
    await tester.pumpWidget(
      const ProviderScope(
        child: MaterialApp(
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: BackupRestorePage(),
        ),
      ),
    );
    final restore = find.text('Choose backup file');
    await tester.scrollUntilVisible(restore, 300);
    await tester.tap(restore);
    await tester.pumpAndSettle();
    expect(picker.opened, isTrue);
    expect(find.byType(AlertDialog), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('a corrupt history stops the restore before settings', (
    tester,
  ) async {
    _settingsRestores = 0;
    final original = FilePickerPlatform.instance;
    FilePickerPlatform.instance = _BackupBytesPicker({
      'settings': const AppSettings().toJson(),
      'history': <Object>[],
    });
    addTearDown(() => FilePickerPlatform.instance = original);
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          settingsProvider.overrideWith(_Settings.new),
          downloadHistoryProvider.overrideWith(_FailingHistory.new),
        ],
        child: const MaterialApp(
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: BackupRestorePage(),
        ),
      ),
    );
    final restore = find.text('Choose backup file');
    await tester.scrollUntilVisible(restore, 300);
    await tester.tap(restore);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Restore'));
    await tester.pumpAndSettle();
    expect(find.text('Failed to restore backup'), findsOneWidget);
    expect(find.textContaining('Restore stopped part way.'), findsNothing);
    expect(_settingsRestores, 0);
    expect(tester.takeException(), isNull);
  });

  testWidgets('a corrupt learning entry stops the restore before settings', (
    tester,
  ) async {
    _settingsRestores = 0;
    const channel = MethodChannel('com.amwolfstein.sistrum/backend');
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    installNativeBackupFixture(NativeBackupFixture(), channel, messenger);
    addTearDown(() => messenger.setMockMethodCallHandler(channel, null));
    const paths = MethodChannel('plugins.flutter.io/path_provider');
    late Directory root;
    late String archivePath;
    // The archive is real files: build it outside the fake clock.
    await tester.runAsync(() async {
      root = await Directory.systemTemp.createTemp('learning-backup-');
      messenger.setMockMethodCallHandler(paths, (_) async => root.path);
      final metadata = await File(p.join(root.path, 'metadata.json'))
          .writeAsString(
            jsonEncode({
              'magic': BackupService.magic,
              'format_version': BackupService.formatVersion,
              'app_version': 'test',
              'data': {'settings': const AppSettings().toJson()},
            }),
          );
      final learning = await File(
        p.join(root.path, BackupService.learningEntry),
      ).writeAsString('{"version":1}\nnot JSON\n');
      archivePath = p.join(root.path, 'backup.sflb');
      final encoder = ZipFileEncoder()..create(archivePath);
      await encoder.addFile(metadata, 'metadata.json');
      await encoder.addFile(learning, BackupService.learningEntry);
      await encoder.close();
    });
    addTearDown(() async {
      messenger.setMockMethodCallHandler(paths, null);
      await root.delete(recursive: true);
    });
    final original = FilePickerPlatform.instance;
    FilePickerPlatform.instance = _BackupPathPicker(archivePath);
    addTearDown(() => FilePickerPlatform.instance = original);
    await tester.pumpWidget(
      ProviderScope(
        overrides: [settingsProvider.overrideWith(_Settings.new)],
        child: const MaterialApp(
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: BackupRestorePage(),
        ),
      ),
    );
    final restore = find.text('Choose backup file');
    await tester.scrollUntilVisible(restore, 300);
    await tester.tap(restore);
    Future<void> waitFor(Finder finder) async {
      for (var attempt = 0; attempt < 100; attempt++) {
        if (finder.evaluate().isNotEmpty) return;
        await tester.runAsync(
          () => Future<void>.delayed(const Duration(milliseconds: 20)),
        );
        await tester.pump(const Duration(milliseconds: 20));
      }
      fail('Did not find $finder');
    }

    await waitFor(find.text('Restore'));
    await tester.tap(find.text('Restore'));
    await waitFor(find.text('Failed to restore backup'));
    // The page cleans its staging in the background; let that finish too.
    for (var attempt = 0; attempt < 50; attempt++) {
      await tester.runAsync(
        () => Future<void>.delayed(const Duration(milliseconds: 20)),
      );
      await tester.pump(const Duration(milliseconds: 20));
    }
    expect(find.textContaining('Restore stopped part way.'), findsNothing);
    expect(_settingsRestores, 0);
    expect(tester.takeException(), isNull);
    await tester.pump(const Duration(seconds: 7));
  });

  testWidgets('a failure after a replacement says the restore stopped part '
      'way', (tester) async {
    _settingsRestores = 0;
    final original = FilePickerPlatform.instance;
    FilePickerPlatform.instance = _BackupBytesPicker({
      'settings': const AppSettings().toJson(),
      'radio': {
        'favorites': [
          {'id': 'radio:custom:1'},
        ],
      },
    });
    addTearDown(() => FilePickerPlatform.instance = original);
    await tester.pumpWidget(
      ProviderScope(
        overrides: [
          settingsProvider.overrideWith(_Settings.new),
          radioProvider.overrideWith(_ThrowingRadio.new),
        ],
        child: const MaterialApp(
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: BackupRestorePage(),
        ),
      ),
    );
    final restore = find.text('Choose backup file');
    await tester.scrollUntilVisible(restore, 300);
    await tester.tap(restore);
    await tester.pumpAndSettle();
    await tester.tap(find.text('Restore'));
    await tester.pumpAndSettle();
    expect(find.textContaining('Restore stopped part way.'), findsOneWidget);
    expect(_settingsRestores, 1);
    expect(tester.takeException(), isNull);
  });

  testWidgets(
    'shows, audiobook folders and stations are counted and restored',
    (tester) async {
      final original = FilePickerPlatform.instance;
      FilePickerPlatform.instance = _BackupBytesPicker({
        'radio': {
          'favorites': [
            {'id': 'radio:custom:1'},
          ],
        },
        'podcasts': {
          'shows': [
            {'id': 'show-1'},
            {'id': 'show-2'},
          ],
        },
        'audiobooks': {
          'folders': [
            {'id': 'folder-1'},
          ],
        },
      });
      addTearDown(() => FilePickerPlatform.instance = original);
      final restored = <String>[];
      await tester.pumpWidget(
        ProviderScope(
          overrides: [
            radioProvider.overrideWith(() => _Radio(restored)),
            podcastsProvider.overrideWith(() => _Podcasts(restored)),
            audiobooksProvider.overrideWith(() => _Audiobooks(restored)),
          ],
          child: const MaterialApp(
            localizationsDelegates: AppLocalizations.localizationsDelegates,
            supportedLocales: AppLocalizations.supportedLocales,
            home: BackupRestorePage(),
          ),
        ),
      );
      expect(find.text('Podcasts, audiobooks and live radio'), findsOneWidget);
      final restore = find.text('Choose backup file');
      await tester.scrollUntilVisible(restore, 300);
      await tester.tap(restore);
      await tester.pumpAndSettle();
      expect(find.text('2 followed shows'), findsOneWidget);
      expect(find.text('1 audiobook folder'), findsOneWidget);
      expect(find.text('1 favorite station'), findsOneWidget);
      await tester.tap(find.text('Restore'));
      await tester.pumpAndSettle();
      expect(restored, ['radio', 'podcasts', 'audiobooks']);
      expect(tester.takeException(), isNull);
    },
  );

  testWidgets('a backup with nothing in it says so instead of restoring', (
    tester,
  ) async {
    final original = FilePickerPlatform.instance;
    // Extensions only, made while none were installed.
    FilePickerPlatform.instance = _BackupBytesPicker({
      'extensions': {'items': <Object>[]},
    });
    addTearDown(() => FilePickerPlatform.instance = original);
    await tester.pumpWidget(
      const ProviderScope(
        child: MaterialApp(
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: BackupRestorePage(),
        ),
      ),
    );
    final restore = find.text('Choose backup file');
    await tester.scrollUntilVisible(restore, 300);
    await tester.tap(restore);
    await tester.pumpAndSettle();
    expect(find.text('This backup has nothing to restore.'), findsOneWidget);
    expect(find.text('Restore'), findsNothing);
    expect(tester.takeException(), isNull);
  });

  testWidgets('reading a chosen backup shows the spinner and blocks a repeat', (
    tester,
  ) async {
    final original = FilePickerPlatform.instance;
    final read = Completer<void>();
    final picker = _BackupBytesPicker({
      'settings': const AppSettings().toJson(),
    }, readGate: read.future);
    FilePickerPlatform.instance = picker;
    addTearDown(() => FilePickerPlatform.instance = original);
    await tester.pumpWidget(
      ProviderScope(
        overrides: [settingsProvider.overrideWith(_Settings.new)],
        child: const MaterialApp(
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: BackupRestorePage(),
        ),
      ),
    );
    final restore = find.text('Choose backup file');
    await tester.scrollUntilVisible(restore, 300);
    await tester.tap(restore);
    await tester.pump();
    await tester.pump();
    expect(picker.opened, 1);
    final row = find.ancestor(of: restore, matching: find.byType(SettingsItem));
    expect(
      find.descendant(of: row, matching: find.byType(AppLoadingIndicator)),
      findsOneWidget,
    );
    await tester.tap(restore);
    await tester.pump();
    expect(picker.opened, 1);

    read.complete();
    await tester.pumpAndSettle();
    expect(find.text('Restore'), findsOneWidget);
    expect(
      find.descendant(of: row, matching: find.byType(AppLoadingIndicator)),
      findsNothing,
    );
    expect(tester.takeException(), isNull);
  });
}
