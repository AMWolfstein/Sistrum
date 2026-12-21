import 'dart:io';

import 'package:flutter/foundation.dart' show visibleForTesting;
import 'package:open_filex/open_filex.dart';
import 'package:path/path.dart' as p;
import 'package:mornye/services/platform_bridge.dart';
import 'package:mornye/services/source_deletion_events.dart';
import 'package:mornye/utils/mime_utils.dart';

/// Returns whether [path] is an absolute local filesystem path (POSIX `/...`
/// or Windows drive/UNC path, excluding root-relative `\...` paths).
bool isAbsoluteLocalPath(String path) {
  final trimmed = path.trim();
  if (trimmed.isEmpty) return false;
  if (trimmed.startsWith('/')) return true;
  return p.windows.isAbsolute(trimmed) && !p.windows.isRootRelative(trimmed);
}

class FileAccessStat {
  final int? size;
  final DateTime? modified;

  const FileAccessStat({this.size, this.modified});
}

/// Deletes [file] when it exists and swallows any error.
Future<void> deleteFileQuietly(File file) async {
  try {
    if (await file.exists()) await file.delete();
  } catch (_) {}
}

bool isContentUri(String? path) {
  return path != null && path.startsWith('content://');
}

bool isSameContentUri(String? first, String? second) {
  if (first == null || second == null) return false;
  if (first == second) return true;
  if (!isContentUri(first) || !isContentUri(second)) return false;

  String decode(String value) {
    try {
      return Uri.decodeFull(value);
    } catch (_) {
      return value;
    }
  }

  return decode(first) == decode(second);
}

/// Pattern matching CUE virtual path suffixes like #track01, #track12, etc.
final _cueTrackSuffix = RegExp(r'#track(\d+)$');

const cueVirtualTrackRequiresSplitMessage =
    'This CUE track is virtual. Use Split into Tracks first.';

bool isCueVirtualPath(String? path) {
  return path != null && _cueTrackSuffix.hasMatch(path);
}

/// Strip the #trackNN suffix from a CUE virtual path to get the base .cue path.
/// Returns the path unchanged if it's not a CUE virtual path.
String stripCueTrackSuffix(String path) {
  return path.replaceFirst(_cueTrackSuffix, '');
}

/// The track number of a CUE virtual path, or null for any other path.
int? cueTrackNumber(String path) {
  final digits = _cueTrackSuffix.firstMatch(path)?.group(1);
  return digits == null ? null : int.tryParse(digits);
}

Future<bool> fileExists(String? path) async {
  if (path == null || path.isEmpty) return false;
  // Network Storage is removed; old network rows are never local files.
  if (path.startsWith('network://')) return false;
  final realPath = isCueVirtualPath(path) ? stripCueTrackSuffix(path) : path;
  if (isContentUri(realPath)) {
    // A phone's content URI can arrive with synced statistics; a computer has
    // no way to open one.

    return PlatformBridge.safExists(realPath);
  }
  return File(realPath).exists();
}

/// Bounded, tri-state checks for destructive library cleanup. Unknown results
/// retain their database rows. CUE tracks are checked against the backing file.
Future<Map<String, bool?>> fileExistenceByPath(List<String> paths) async {
  final realPaths = {for (final path in paths) path: stripCueTrackSuffix(path)};
  final results = <String, bool?>{};
  final unique = realPaths.values.toSet();
  final saf = unique.where(isContentUri).toList(growable: false);
  const batchSize = 64;
  for (var start = 0; start < saf.length; start += batchSize) {
    final end = start + batchSize < saf.length ? start + batchSize : saf.length;
    final batch = saf.sublist(start, end);
    try {
      results.addAll(await PlatformBridge.safExistsBatch(batch));
    } catch (_) {
      // Missing native method on an older build is also inconclusive.
    }
  }
  // Network rows from the removed feature remain inconclusive.
  final local = unique
      .where((path) => !isContentUri(path) && !path.startsWith('network://'))
      .toList();
  const concurrency = 16;
  for (var start = 0; start < local.length; start += concurrency) {
    final end = start + concurrency < local.length
        ? start + concurrency
        : local.length;
    await Future.wait(
      local.sublist(start, end).map((path) async {
        results[path] = await _localFileState(path);
      }),
    );
  }
  return {for (final item in realPaths.entries) item.key: results[item.value]};
}

/// Whether a download's file is still on storage, for removing its History
/// row: false only when storage that can be read no longer holds it, null when
/// that cannot be told (a permission error, or a drive, card or share that is
/// not there right now). CUE tracks are checked against the backing file.
Future<bool?> storedFileState(String? path) async {
  if (path == null || path.isEmpty) return null;
  // Offline network paths remain inconclusive, as in [fileExistenceByPath].
  if (path.startsWith('network://')) return null;
  final realPath = stripCueTrackSuffix(path);
  if (isContentUri(realPath)) {
    // A computer cannot open a phone's content URI; see [fileExists].

    try {
      return await PlatformBridge.safExists(realPath);
    } catch (_) {
      return null;
    }
  }
  return _localFileState(realPath);
}

Future<bool?> _localFileState(String path) async {
  if (path.isEmpty) return null;
  try {
    final stat = await File(path).stat();
    if (stat.type == FileSystemEntityType.notFound) {
      // Dart's stat also returns notFound for permission errors. Opening
      // exposes the OS error without reading the audio file's contents.
      final handle = await File(path).open();
      await handle.close();
    }
    return true;
  } on FileSystemException catch (error) {
    final code = error.osError?.errorCode;
    final absent = code == 2 || code == (20);
    if (!absent) return null;
    return await _storageAvailableFor(path) ? false : null;
  } catch (_) {
    return null;
  }
}

/// Whether the storage that held [path] is there to be asked. An unplugged
/// drive, an ejected card or an unmounted share takes its whole folder tree
/// with it, and the files return when it does, so their absence alone is no
/// deletion. A deleted album or artist folder still leaves a parent folder on
/// the same storage, which keeps that removal conclusive.
Future<bool> _storageAvailableFor(String path) async {
  var directory = p.dirname(path);
  for (var depth = 0; depth < 64; depth++) {
    final FileSystemEntityType type;
    try {
      type = await FileSystemEntity.type(directory);
    } catch (_) {
      return false;
    }
    if (type == FileSystemEntityType.directory) {
      return !isStorageMountContainer(directory);
    }
    if (type != FileSystemEntityType.notFound) return false;
    final parent = p.dirname(directory);
    if (parent == directory) return false;
    directory = parent;
  }
  return false;
}

/// Folders that hold mounted drives, cards and shares rather than files of
/// their own: a filesystem root, a Windows drive or share root, `/Volumes` on
/// macOS, the `/media`, `/run/media` and `/mnt` mount points on Linux, and
/// `/storage` on Android. When one of these is the nearest folder left of a
/// file's path, the storage beneath it is gone, not the file.
@visibleForTesting
bool isStorageMountContainer(String directory, {p.Context? context}) {
  final path = context ?? p.context;
  final normalized = path.normalize(directory);
  if (path.rootPrefix(normalized) == normalized ||
      path.dirname(normalized) == normalized) {
    return true;
  }
  if (path.style == p.Style.windows) return false;
  return switch (path.split(normalized).skip(1).toList()) {
    ['Volumes'] ||
    ['media'] ||
    ['media', _] ||
    ['run', 'media'] ||
    ['run', 'media', _] ||
    ['mnt'] ||
    ['mnt', _] ||
    ['storage'] ||
    ['storage', 'emulated'] => true,
    _ => false,
  };
}

/// Whether [directory] is a folder the system or the user keeps for more
/// than one library: a mount container, a drive or volume, a folder right
/// inside one (such as Android's Music or Download), the home folder or a
/// folder right inside it. Cleanup never deletes these, even when empty.
bool isSharedTopFolder(String directory, {p.Context? context, String? home}) {
  final path = context ?? p.context;
  final normalized = path.normalize(directory);
  var current = normalized;
  for (var depth = 0; depth <= 2; depth++) {
    if (isStorageMountContainer(current, context: path)) return true;
    current = path.dirname(current);
  }
  final homeFolder = home ?? _homeFolder();
  if (homeFolder == null || homeFolder.isEmpty) return false;
  final normalizedHome = path.normalize(homeFolder);
  return path.equals(normalized, normalizedHome) ||
      path.isWithin(normalized, normalizedHome) ||
      path.equals(path.dirname(normalized), normalizedHome);
}

String? _homeFolder() => Platform.environment['HOME'];

/// Deletes [path] and reports whether the file is confirmed absent afterward.
///
/// SAF providers are allowed to reject a delete request by returning `false`.
/// Callers that also remove a Library row must only do so when this returns
/// `true`, otherwise the app would hide a file that still exists on storage.
/// A guarded delete requires a positive deletion result. Run its check after
/// releasing the local player, immediately before touching the file.
Future<bool> deleteFile(
  String? path, {
  SourceDeletionEvents? deletionEvents,
  Future<bool> Function()? beforeDelete,
}) async {
  if (path == null || path.isEmpty) return false;
  if (path.startsWith('EXISTS:')) {
    path = path.substring(7).trim();
    if (path.isEmpty) return false;
  }
  // CUE virtual paths should NOT be deleted through this function —
  // deleting album.cue would remove ALL tracks. Callers should handle
  // CUE deletion specially (e.g. only delete when all tracks are removed).
  if (isCueVirtualPath(path)) return false;
  bool confirmedAbsent;
  try {
    if (path.startsWith('network://')) {
      return false;
    } else if (isContentUri(path)) {
      if (beforeDelete != null && !await beforeDelete()) return false;
      final deleted = await PlatformBridge.safDelete(path);
      confirmedAbsent =
          deleted ||
          (beforeDelete == null && !await PlatformBridge.safExists(path));
    } else {
      final source = path;
      return await (deletionEvents ?? SourceDeletionEvents.instance).delete(
        source,
        () async {
          final file = File(source);
          if (beforeDelete != null) {
            if (!await beforeDelete()) return false;
            await file.delete();
          } else if (await file.exists()) {
            await file.delete();
          }
          return !await file.exists();
        },
      );
    }
  } catch (_) {
    return false;
  }
  if (confirmedAbsent) {
    await (deletionEvents ?? SourceDeletionEvents.instance).publish(path);
  }
  return confirmedAbsent;
}

Future<FileAccessStat?> fileStat(String? path) async {
  if (path == null || path.isEmpty) return null;
  if (path.startsWith('network://')) return null;
  final realPath = isCueVirtualPath(path) ? stripCueTrackSuffix(path) : path;
  if (isContentUri(realPath)) {
    final stat = await PlatformBridge.safStat(realPath);
    final exists = stat['exists'] as bool? ?? true;
    if (!exists) return null;
    return FileAccessStat(
      size: stat['size'] as int?,
      modified: stat['modified'] != null
          ? DateTime.fromMillisecondsSinceEpoch(stat['modified'] as int)
          : null,
    );
  }

  final stat = await FileStat.stat(realPath);
  if (stat.type == FileSystemEntityType.notFound) {
    // Dart stat hides every OS error behind notFound. A metadata-only lookup
    // exposes the errno without opening or copying audio on the normal path.
    try {
      return FileAccessStat(size: await File(realPath).length());
    } on FileSystemException catch (error) {
      final code = error.osError?.errorCode;
      if (code == 2 || code == (20)) return null;
      rethrow;
    }
  }
  return FileAccessStat(size: stat.size, modified: stat.modified);
}

Future<void> openFile(String path) async {
  if (isCueVirtualPath(path)) {
    throw Exception(cueVirtualTrackRequiresSplitMessage);
  }

  if (path.startsWith('network://')) {
    throw Exception('Network Storage has been removed');
  }
  final realPath = path;
  final uri = Uri.tryParse(realPath);
  if (uri != null && (uri.scheme == 'http' || uri.scheme == 'https')) {
    await PlatformBridge.openContentUri(
      realPath,
      mimeType: audioMimeTypeForPath(uri.path),
    );
    return;
  }
  if (isContentUri(realPath)) {
    await PlatformBridge.openContentUri(realPath, mimeType: '');
    return;
  }

  final mimeType = audioMimeTypeForPath(realPath);
  final result = await OpenFilex.open(realPath, type: mimeType);
  if (result.type != ResultType.done) {
    throw Exception(result.message);
  }
}
