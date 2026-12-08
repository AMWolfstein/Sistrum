import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:share_plus/share_plus.dart';

typedef ShareGeneratedFile = Future<ShareResult> Function(ShareParams params);

/// Shares [file] and reports whether the person chose a share target. A
/// dismissed sheet is not an export.
Future<bool> exportGeneratedFile(
  File file,
  String title, {
  @visibleForTesting ShareGeneratedFile? share,
}) async {
  final result = await (share ?? SharePlus.instance.share)(
    ShareParams(files: [XFile(file.path)], text: title),
  );
  return result.status != ShareResultStatus.dismissed;
}
