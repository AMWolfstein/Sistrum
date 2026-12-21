import 'dart:io';

import 'package:share_plus/share_plus.dart';

/// Returns false if the user dismissed the save or share dialog.
Future<bool> exportGeneratedFile(File file, String title) async {
  final result = await SharePlus.instance.share(
    ShareParams(files: [XFile(file.path)], text: title),
  );
  return result.status != ShareResultStatus.dismissed;
}
