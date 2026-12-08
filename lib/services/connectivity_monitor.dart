import 'package:connectivity_plus/connectivity_plus.dart';

/// Reads and watches the platform's connectivity changes.
class ConnectivityMonitor {
  ConnectivityMonitor({Connectivity? connectivity})
    : _connectivity = connectivity ?? Connectivity();

  static final ConnectivityMonitor instance = ConnectivityMonitor();

  final Connectivity _connectivity;

  late final Stream<List<ConnectivityResult>> changes =
      _connectivity.onConnectivityChanged;

  /// The current connectivity, read once without opening the event channel.
  Future<List<ConnectivityResult>> check() => _connectivity.checkConnectivity();
}
