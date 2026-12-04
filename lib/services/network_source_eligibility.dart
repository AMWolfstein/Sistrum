import 'package:mornye/services/network_storage_service.dart';

/// Whether [source] is a network source that can keep an offline copy:
/// a scanned `network://` file from a real (non-virtual) connection.
bool canSaveNetworkOfflineSource(String source) {
  final uri = Uri.tryParse(source);
  return uri?.scheme == 'network' &&
      uri!.host.isNotEmpty &&
      uri.userInfo.isEmpty &&
      !uri.hasPort &&
      !uri.hasQuery &&
      !uri.hasFragment &&
      NetworkStorageService.instance.virtualFor(uri.host) == null;
}
