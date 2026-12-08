import 'dart:io';

import 'package:path/path.dart' as p;
import 'package:mornye/utils/cover_art_utils.dart';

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
  final temporary =
      p
          .split(normalized)
          .any((part) => part.startsWith('download_cover_preview_')) ||
      p.isWithin(p.normalize(Directory.systemTemp.path), normalized);
  return temporary ? null : value;
}
