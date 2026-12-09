import 'dart:io';

import 'package:audio_service/audio_service.dart' show MediaItem;
import 'package:path/path.dart' as p;
import 'package:sistrum/utils/cover_art_utils.dart';

/// The local path an absolute path or `file://` reference names.
String? coverReferencePath(String reference) {
  if (File(reference).isAbsolute) return reference;
  final uri = Uri.tryParse(reference);
  if (uri == null || !uri.isScheme('file')) return null;
  try {
    return uri.toFilePath();
  } on UnsupportedError {
    return null;
  }
}

/// [reference] when it names a cover that outlasts this run, else null: a
/// loopback URL ends with the app's process, and a file in a temporary
/// folder goes with the next purge. Other references pass unchanged.
String? durableCoverReference(String? reference) {
  final value = reference?.trim();
  if (value == null || value.isEmpty) return null;
  final uri = Uri.tryParse(value);
  if (uri != null && (uri.isScheme('http') || uri.isScheme('https'))) {
    return isLoopbackHost(uri.host) ? null : value;
  }
  final path = coverReferencePath(value);
  if (path == null) return value;
  final normalized = p.normalize(path);
  // Download previews are read to a temporary folder.
  final parts = p.split(normalized);
  final temporary =
      parts.any((part) => part.startsWith('download_cover_preview_')) ||
      parts.contains('track_artwork') ||
      p.isWithin(p.normalize(Directory.systemTemp.path), normalized);
  return temporary ? null : value;
}

/// [item]'s durable cover: its own cover when it outlasts this run, else the
/// song's cover kept in `originalArtUri` while a track artwork folder
/// replaces the displayed one.
String? durableMediaCover(MediaItem item) =>
    durableCoverReference(item.artUri?.toString()) ??
    durableCoverReference(item.extras?['originalArtUri']?.toString());
