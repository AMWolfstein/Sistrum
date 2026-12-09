import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart' show visibleForTesting;
import 'package:path/path.dart' as p;
import 'package:path_provider/path_provider.dart';
import 'package:sistrum/services/ffmpeg_metadata.dart';
import 'package:sistrum/utils/file_access.dart';
import 'package:sistrum/utils/library_artist_name.dart';
import 'package:sistrum/utils/logger.dart';

final _log = AppLogger('ArtistPictures');

/// The most a chosen picture keeps on its longest side.
const _customMaxDimension = 1024;

/// A name without a picture is looked up again after this long.
const artistPictureLookupInterval = Duration(days: 30);

/// The most files and bytes the native archive reader restores for chosen
/// artist pictures. A backup is checked against the same limits before it is
/// written, so it cannot create a file its own restore rejects.
const artistPictureBackupFileLimit = 4096;
const artistPictureBackupByteLimit = 256 << 20;
const artistPictureBackupEachByteLimit = 20 << 20;

/// Thrown instead of writing a backup whose artist pictures are over the
/// limits the restore accepts. [pictures] excludes `index.json`, which the
/// limits count like the restore does.
class ArtistPictureBackupLimitException implements Exception {
  const ArtistPictureBackupLimitException({
    required this.pictures,
    required this.bytes,
  });

  final int pictures;
  final int bytes;
}

/// What is kept for one Library artist's portrait.
class ArtistPictureRecord {
  const ArtistPictureRecord({this.custom, this.found, this.lookedUp});

  factory ArtistPictureRecord.fromJson(Map<String, dynamic> json) {
    final lookedUp = json['lookedUp'];
    return ArtistPictureRecord(
      custom: json['custom'] as String?,
      found: json['found'] as String?,
      lookedUp: lookedUp is int
          ? DateTime.fromMillisecondsSinceEpoch(lookedUp)
          : null,
    );
  }

  /// The picture the person chose: a file name in the store's folder.
  final String? custom;

  /// A picture found by the artist's name: a link.
  final String? found;

  /// When the name was last looked up, with or without a result.
  final DateTime? lookedUp;

  bool get isEmpty => custom == null && found == null && lookedUp == null;

  /// Whether the name should be looked up at [now]: never asked, or asked
  /// without a result [artistPictureLookupInterval] ago.
  bool lookupDue(DateTime now) {
    if (found != null) return false;
    final asked = lookedUp;
    return asked == null ||
        now.difference(asked) >= artistPictureLookupInterval;
  }

  Map<String, dynamic> toJson() => {
    'custom': ?custom,
    'found': ?found,
    'lookedUp': ?lookedUp?.millisecondsSinceEpoch,
  };
}

/// Portraits of Library artists, keyed by the name the Artists page groups
/// by: the picture the person chose (a file here) and the one found by name
/// (a link). One index file; a chosen picture is never dropped on its own.
class ArtistPictureStore {
  ArtistPictureStore({
    Future<Directory> Function()? directory,
    Future<bool> Function(String input, String output)? resize,
  }) : _directory = directory ?? getApplicationSupportDirectory,
       _resize = resize ?? _resizeWithFFmpeg;

  static final instance = ArtistPictureStore();

  final Future<Directory> Function() _directory;
  final Future<bool> Function(String input, String output) _resize;
  Future<Map<String, ArtistPictureRecord>>? _recordsFuture;
  Future<Map<String, ArtistPictureRecord>> get _records =>
      _recordsFuture ??= _readIndex();
  Future<void> _writing = Future.value();
  bool _restoring = false;
  bool _cleanedRestoreLeftovers = false;

  static Future<bool> _resizeWithFFmpeg(String input, String output) =>
      FFmpegMetadata.resizeCoverArt(
        inputPath: input,
        outputPath: output,
        maxDimension: _customMaxDimension,
      );

  Future<Directory> get directory async =>
      Directory(p.join((await _directory()).path, 'artist_pictures'));

  Future<Directory> get _root => directory;

  /// The files (the index and chosen pictures) a backup carries. Throws when
  /// they exceed what a restore accepts, before anything is written.
  Future<List<({String path, String name})>> backupFiles() async {
    final root = await directory;
    if (!await root.exists()) return const [];
    final files = <({String path, String name})>[];
    var bytes = 0;
    var pictures = 0;
    var tooLarge = false;
    for (final entity in root.listSync(followLinks: false)) {
      if (entity is! File || entity.path.endsWith('.tmp')) continue;
      final length = entity.lengthSync();
      bytes += length;
      if (length > artistPictureBackupEachByteLimit) tooLarge = true;
      if (p.basename(entity.path) != 'index.json') pictures++;
      files.add((
        path: entity.path,
        name: 'artist_pictures/${p.basename(entity.path)}',
      ));
    }
    if (files.length > artistPictureBackupFileLimit ||
        bytes > artistPictureBackupByteLimit ||
        tooLarge) {
      throw ArtistPictureBackupLimitException(pictures: pictures, bytes: bytes);
    }
    return files;
  }

  /// Replaces the store with [source], as a backup holds it. The pictures are
  /// copied beside the old store first, so a failed copy or swap keeps them.
  /// The whole replacement runs in the index write chain, so a write started
  /// while it copies waits and applies to the restored index.
  Future<void> replaceFromDirectory(
    Directory source, {
    @visibleForTesting
    Future<void> Function(File source, String target)? copyFile,
    @visibleForTesting
    Future<void> Function(Directory previous)? deletePrevious,
  }) {
    final pending = _writing;
    final replace = () async {
      try {
        await pending;
      } catch (_) {}
      _restoring = true;
      try {
        final root = await directory;
        final parent = root.parent;
        await parent.create(recursive: true);
        final stamp = DateTime.now().microsecondsSinceEpoch;
        final staging = Directory(
          p.join(parent.path, 'artist_pictures.restore_$stamp'),
        );
        final previous = Directory(
          p.join(parent.path, 'artist_pictures.previous_$stamp'),
        );
        await staging.create(recursive: true);
        try {
          await for (final entity in source.list(followLinks: false)) {
            if (entity is! File || entity.path.endsWith('.tmp')) continue;
            final target = p.join(staging.path, p.basename(entity.path));
            if (copyFile != null) {
              await copyFile(entity, target);
            } else {
              await entity.copy(target);
            }
          }
          if (await root.exists()) await root.rename(previous.path);
          try {
            await staging.rename(root.path);
          } catch (_) {
            if (await previous.exists() && !await root.exists()) {
              await previous.rename(root.path);
            }
            rethrow;
          }
          if (await previous.exists()) {
            if (deletePrevious != null) {
              await deletePrevious(previous);
            } else {
              await previous.delete(recursive: true);
            }
          }
        } finally {
          if (await staging.exists()) await staging.delete(recursive: true);
        }
      } finally {
        // The directory may already be the restored one even when removing
        // its predecessor failed, so never keep the old index in memory.
        _recordsFuture = null;
        _restoring = false;
      }
    }();
    _writing = replace;
    return replace;
  }

  /// Removes what an interrupted restore left beside the store. When the old
  /// store had already moved aside, the newest previous copy is put back.
  Future<void> _cleanupInterruptedRestores(Directory root) async {
    if (_cleanedRestoreLeftovers || _restoring) return;
    _cleanedRestoreLeftovers = true;
    final parent = root.parent;
    if (!await parent.exists()) return;
    final restores = <Directory>[];
    final previous = <Directory>[];
    await for (final entity in parent.list(followLinks: false)) {
      if (entity is! Directory) continue;
      final name = p.basename(entity.path);
      if (name.startsWith('artist_pictures.restore_')) {
        restores.add(entity);
      } else if (name.startsWith('artist_pictures.previous_')) {
        previous.add(entity);
      }
    }
    if (restores.isEmpty && previous.isEmpty) return;
    try {
      if (!await root.exists() && previous.isNotEmpty) {
        previous.sort(
          (a, b) => p.basename(a.path).compareTo(p.basename(b.path)),
        );
        final newest = previous.removeLast();
        await newest.rename(root.path);
      }
    } catch (_) {}
    for (final directory in [...restores, ...previous]) {
      try {
        if (await directory.exists()) await directory.delete(recursive: true);
      } catch (_) {}
    }
  }

  Future<Map<String, ArtistPictureRecord>> _readIndex() async {
    final root = await directory;
    await _cleanupInterruptedRestores(root);
    final records = <String, ArtistPictureRecord>{};
    try {
      final index = File(p.join(root.path, 'index.json'));
      final json =
          jsonDecode(await index.readAsString()) as Map<String, dynamic>;
      for (final MapEntry(:key, :value) in json.entries) {
        if (value is Map<String, dynamic>) {
          records[key] = ArtistPictureRecord.fromJson(value);
        }
      }
    } on PathNotFoundException {
      // The first update creates the index.
    } catch (error) {
      _log.w('Ignoring the artist picture index: ${error.runtimeType}');
    }
    return records;
  }

  /// Changes [artist]'s record and saves the index; one change at a time.
  Future<void> _update(
    String artist,
    ArtistPictureRecord Function(ArtistPictureRecord) change,
  ) {
    final key = libraryArtistKey(artist);
    if (key.isEmpty) return Future.value();
    final previous = _writing;
    final update = () async {
      // A failed write must not poison later ones: clear the failed link
      // before applying the next change.
      try {
        await previous;
      } catch (_) {}
      final records = await _records;
      final next = change(records[key] ?? const ArtistPictureRecord());
      if (next.isEmpty) {
        records.remove(key);
      } else {
        records[key] = next;
      }
      final root = await _root;
      await root.create(recursive: true);
      final draft = File(p.join(root.path, 'index.json.tmp'));
      await draft.writeAsString(
        jsonEncode({
          for (final entry in records.entries) entry.key: entry.value.toJson(),
        }),
      );
      await draft.rename(p.join(root.path, 'index.json'));
    }();
    _writing = update;
    return update;
  }

  Future<ArtistPictureRecord?> read(String artist) async =>
      (await _records)[libraryArtistKey(artist)];

  /// The file of the picture chosen for [artist]; null without one or when
  /// the file is gone.
  Future<String?> customPath(String artist) async {
    final name = (await read(artist))?.custom;
    if (name == null) return null;
    final file = File(p.join((await _root).path, name));
    return await file.exists() ? file.path : null;
  }

  /// Keeps a copy of the image at [sourcePath], at most 1024 pixels a side,
  /// as [artist]'s picture and returns its path. Throws when the image
  /// cannot be read.
  Future<String> setCustom(String artist, String sourcePath) async {
    final key = libraryArtistKey(artist);
    if (key.isEmpty) throw ArgumentError.value(artist, 'artist');
    // Load (and recover) the index before making the folder: a restore cut
    // short may have left the only good store beside it, and an empty folder
    // here would make the cleanup delete that store.
    await _records;
    final root = await _root;
    await root.create(recursive: true);
    // A new name each time: a replaced picture never shows from a cache.
    final digest = sha1.convert(utf8.encode(key)).toString().substring(0, 16);
    final name = '$digest-${DateTime.now().microsecondsSinceEpoch}.jpg';
    final path = p.join(root.path, name);
    if (!await _resize(sourcePath, path)) {
      await deleteFileQuietly(File(path));
      throw StateError('Unable to read the chosen picture');
    }
    String? previous;
    await _update(artist, (record) {
      previous = record.custom;
      return ArtistPictureRecord(
        custom: name,
        found: record.found,
        lookedUp: record.lookedUp,
      );
    });
    if (previous != null && previous != name) {
      await deleteFileQuietly(File(p.join(root.path, previous)));
    }
    return path;
  }

  /// Forgets the picture chosen for [artist] and deletes its file.
  Future<void> removeCustom(String artist) async {
    String? previous;
    await _update(artist, (record) {
      previous = record.custom;
      return ArtistPictureRecord(
        found: record.found,
        lookedUp: record.lookedUp,
      );
    });
    if (previous != null) {
      await deleteFileQuietly(File(p.join((await _root).path, previous)));
    }
  }

  /// Records a lookup of [artist] by name at [now]: the picture's link, or
  /// null when none was found.
  Future<void> saveLookup(String artist, String? url, {DateTime? now}) =>
      _update(
        artist,
        (record) => ArtistPictureRecord(
          custom: record.custom,
          found: url ?? record.found,
          lookedUp: now ?? DateTime.now(),
        ),
      );
}
