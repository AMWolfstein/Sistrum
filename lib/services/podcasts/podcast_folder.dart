import 'dart:io';

import 'package:sistrum/services/platform_bridge.dart';
import 'package:sistrum/utils/file_access.dart';
import 'package:path/path.dart' as p;

/// Files episode downloads in the Android storage tree the listener chose;
/// files there are content URIs.
class PodcastFolderWriter {
  const PodcastFolderWriter();

  /// Moves [file] to [folder]/[showName]/[fileName], with a number added
  /// when that name is taken, and returns the content URI it was given.
  Future<String> place(
    File file, {
    required String folder,
    required String showName,
    required String fileName,
    required String mimeType,
  }) async {
    if (!isContentUri(folder)) {
      throw FileSystemException(
        'The episode folder is not a storage tree',
        folder,
      );
    }
    final result = await PlatformBridge.createUniqueSafFileFromPath(
      treeUri: folder,
      relativeDir: showName,
      fileName: fileName,
      mimeType: mimeType,
      srcPath: file.path,
    );
    final error = result['error']?.toString().trim() ?? '';
    if (error.isNotEmpty) throw FileSystemException(error, folder);
    final uri = result['uri']?.toString().trim() ?? '';
    if (uri.isEmpty) {
      throw FileSystemException('The folder took no file', folder);
    }
    await file.delete();
    return uri;
  }

  Future<bool> exists(String path) => fileExists(path);

  /// The size of [path] in bytes, or null when it is gone.
  Future<int?> size(String path) async {
    if (!isContentUri(path)) {
      final file = File(path);
      return await file.exists() ? file.length() : null;
    }
    return (await fileStat(path))?.size;
  }

  Future<void> delete(String path) async {
    if (isContentUri(path)) {
      await PlatformBridge.safDelete(path);
    } else {
      final file = File(path);
      if (await file.exists()) await file.delete();
    }
  }
}

/// [folder] as a path to compare: a storage tree URI as the device path it
/// names, so it compares with library folders given either way.
String podcastFolderPath(String folder) {
  if (!isContentUri(folder)) return folder;
  final segments = Uri.tryParse(folder)?.pathSegments ?? const <String>[];
  final tree = segments.indexOf('tree');
  if (tree < 0 || tree + 1 >= segments.length) return folder;
  final id = segments[tree + 1];
  final colon = id.indexOf(':');
  if (colon <= 0) return folder;
  final volume = id.substring(0, colon);
  final rest = id.substring(colon + 1);
  final root = volume == 'primary' ? '/storage/emulated/0' : '/storage/$volume';
  return rest.isEmpty ? root : p.posix.join(root, rest);
}

/// Whether [folder] is one of [libraryFolders] or inside one, where the
/// library scan would list its episodes as songs.
bool podcastFolderInLibrary(String folder, Iterable<String> libraryFolders) {
  final path = podcastFolderPath(folder);
  for (final library in libraryFolders) {
    final root = podcastFolderPath(library);
    if (root.isEmpty) continue;
    if (p.equals(root, path) || p.isWithin(root, path)) {
      return true;
    }
  }
  return false;
}
