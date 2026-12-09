import 'dart:async';

import 'package:connectivity_plus/connectivity_plus.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/services/connectivity_monitor.dart';

class _Connectivity implements Connectivity {
  _Connectivity(this.read);

  final Future<List<ConnectivityResult>> Function() read;
  final events = StreamController<List<ConnectivityResult>>.broadcast();
  int checks = 0;
  int watches = 0;

  Future<void> dispose() => events.close();

  @override
  Future<List<ConnectivityResult>> checkConnectivity() {
    checks++;
    return read();
  }

  @override
  Stream<List<ConnectivityResult>> get onConnectivityChanged {
    watches++;
    return events.stream;
  }
}

void main() {
  test('native monitoring keeps its stream and does not poll', () async {
    final connectivity = _Connectivity(() => throw StateError('must not poll'));
    addTearDown(connectivity.dispose);
    final monitor = ConnectivityMonitor(connectivity: connectivity);
    final first = monitor.changes.first;
    connectivity.events.add([ConnectivityResult.wifi]);
    expect(await first, [ConnectivityResult.wifi]);
    expect(connectivity.checks, 0);
    expect(connectivity.watches, 1);
    await connectivity.events.close();
  });
}
