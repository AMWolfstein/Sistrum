import 'package:flutter/services.dart';

class LocalNetworkPermissionException implements Exception {
  const LocalNetworkPermissionException();

  @override
  String toString() => 'Local network permission is required';
}

/// Android 17 gates LAN sockets, including Cast discovery and local extension
/// servers.
class LocalNetworkAccess {
  LocalNetworkAccess({
    MethodChannel channel = const MethodChannel(
      'com.amwolfstein.sistrum/local_network',
    ),
  }) : _channel = channel;

  static final instance = LocalNetworkAccess();
  final MethodChannel _channel;
  Future<void>? _pending;
  Future<bool>? _checking;

  /// For settings that open LAN access before any target is known, such as
  /// extension requests to a local media server.
  Future<void> ensureGranted() async {
    if (await isGranted()) return;
    await (_pending ??= _request().whenComplete(() => _pending = null));
  }

  /// Whether LAN access is allowed.
  Future<bool> isGranted() {
    return _checking ??= _channel
        .invokeMethod<bool>('isGranted')
        .then((value) => value == true)
        .whenComplete(() => _checking = null);
  }

  Future<void> _request() async {
    if (await _channel.invokeMethod<bool>('request') != true) {
      throw const LocalNetworkPermissionException();
    }
  }
}
