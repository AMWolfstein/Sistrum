import 'dart:convert';
import 'dart:io';

import 'package:archive/archive_io.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/services/history_database.dart';
import 'package:sistrum/services/history_schema.dart';
import 'package:path/path.dart' as p;
import 'package:sqflite_common_ffi/sqflite_ffi.dart';

/// Emulates the Rust backup archive and history data jobs for host tests.
class NativeBackupFixture {
  NativeBackupFixture({this.historyRows = const []});

  final List<Map<String, dynamic>> historyRows;
  int historyExports = 0;
  int _restoreSequence = 0;

  Future<Object?> handle(MethodCall call) async {
    if (call.method != 'runNativeDataJob') {
      throw StateError('Unexpected backend call: ${call.method}');
    }
    final args = call.arguments as Map;
    final raw = args['request_json'];
    final request = raw is String
        ? (jsonDecode(raw) as Map).cast<String, dynamic>()
        : Map<String, dynamic>.from(raw as Map);
    switch (request['operation']) {
      case 'backup_archive_write':
        return _writeArchive(request);
      case 'backup_archive_read':
        return _readArchive(request);
      case 'backup_history_export':
        return _exportHistory(request);
      case 'backup_history_import':
        return {'committed': true};
      default:
        throw StateError('Unexpected native data job: ${request['operation']}');
    }
  }

  Future<Map<String, dynamic>> _writeArchive(
    Map<String, dynamic> request,
  ) async {
    final files = (request['files'] as List).cast<Map<Object?, Object?>>();
    final encoder = ZipFileEncoder()..create(request['output_path'] as String);
    try {
      for (final file in files) {
        await encoder.addFile(
          File(file['path'] as String),
          file['name'] as String,
          file['store'] == true ? ZipFileEncoder.store : null,
        );
      }
    } finally {
      await encoder.close();
    }
    return {'published': true, 'count': files.length};
  }

  Future<Map<String, dynamic>> _readArchive(
    Map<String, dynamic> request,
  ) async {
    final temporary = request['temporary_directory'] as String;
    final staging = await Directory(
      p.join(temporary, 'fixture-restore-${_restoreSequence++}'),
    ).create(recursive: true);
    try {
      return await _readArchiveInto(request, staging);
    } catch (_) {
      try {
        await staging.delete(recursive: true);
      } catch (_) {}
      rethrow;
    }
  }

  Future<Map<String, dynamic>> _readArchiveInto(
    Map<String, dynamic> request,
    Directory staging,
  ) async {
    final archive = ZipDecoder().decodeBytes(
      await File(request['input_path'] as String).readAsBytes(),
    );
    Future<File> extract(String name, [String? as]) async {
      final entry = archive.find(name)!;
      final target = File(p.join(staging.path, as ?? name));
      await target.parent.create(recursive: true);
      await target.writeAsBytes(List<int>.from(entry.content as List));
      return target;
    }

    final metadata = await extract('metadata.json');
    final root = jsonDecode(await metadata.readAsString()) as Map;
    final data = root['data'] as Map;
    String? historyPath;
    if (archive.find('history.ndjson') != null) {
      historyPath = (await extract('history.ndjson')).path;
    }
    String? learningPath;
    if (archive.find('learning.ndjson') != null) {
      learningPath = (await extract('learning.ndjson')).path;
    }
    String? profilePhotoPath;
    final profile = data['profile'];
    if (profile is Map && profile['photo'] != null) {
      final photo = profile['photo'];
      if (photo != 'profile/avatar.png' ||
          archive.find('profile/avatar.png') == null) {
        throw const FormatException('Invalid backup profile photo');
      }
      profilePhotoPath = (await extract('profile/avatar.png')).path;
    }
    String? artistPicturesPath;
    if (data['artist_pictures'] == true) {
      final directory = await Directory(
        p.join(staging.path, 'artist_pictures'),
      ).create(recursive: true);
      for (final entry in archive.files) {
        final name = entry.name;
        if (!name.startsWith('artist_pictures/')) continue;
        final file = name.substring('artist_pictures/'.length);
        if (file.isEmpty || file.contains('/')) continue;
        await extract(name, p.join('artist_pictures', file));
      }
      artistPicturesPath = directory.path;
    }
    final covers = <String, Map<String, dynamic>>{};
    final manifest = data['playlist_covers'];
    if (manifest is Map) {
      for (final entry in manifest.entries) {
        if (entry.value is! Map) continue;
        final cover = Map<String, dynamic>.from(entry.value as Map);
        final name = cover['file'] as String?;
        if (name == null || !name.startsWith('covers/')) continue;
        final ext = cover['ext'] as String? ?? p.extension(name);
        final file = await extract(name, 'covers/${entry.key}$ext');
        covers[entry.key as String] = <String, dynamic>{
          'path': file.path,
          'ext': ext,
        };
      }
    }
    return {
      'published': true,
      'temporary_directory_path': staging.path,
      'metadata_path': metadata.path,
      'history_path': historyPath,
      'learning_path': learningPath,
      'artist_pictures_path': artistPicturesPath,
      'profile_photo_path': profilePhotoPath,
      'playlist_covers': covers,
    };
  }

  Future<Map<String, dynamic>> _exportHistory(
    Map<String, dynamic> request,
  ) async {
    historyExports++;
    final sink = File(request['ndjson_path'] as String).openWrite();
    try {
      for (final row in historyRows) {
        sink.writeln(jsonEncode(row));
      }
    } finally {
      await sink.close();
    }
    return {'published': true, 'count': historyRows.length};
  }
}

/// Installs [fixture] on the app backend channel for one test.
void installNativeBackupFixture(
  NativeBackupFixture fixture,
  MethodChannel channel,
  TestDefaultBinaryMessenger messenger,
) {
  messenger.setMockMethodCallHandler(channel, fixture.handle);
}

/// A real History schema for the native export snapshot.
Future<Database> openBackupHistoryDatabase() async {
  sqfliteFfiInit();
  final database = await databaseFactoryFfi.openDatabase(inMemoryDatabasePath);
  await HistorySchema.create(database, HistoryDatabase.schemaVersion);
  HistoryDatabase.debugReplaceDatabaseForTest(database);
  return database;
}
