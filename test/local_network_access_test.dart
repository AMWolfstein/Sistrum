import 'dart:async';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sistrum/services/local_network_access.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  const channel = MethodChannel('com.amwolfstein.sistrum/local_network');
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;

  var granted = false;
  var allowRequest = true;
  var checks = 0;
  var requests = 0;
  Completer<bool>? pending;

  setUp(() {
    granted = false;
    allowRequest = true;
    checks = 0;
    requests = 0;
    pending = null;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'isGranted') {
        checks++;
        return granted;
      }
      expect(call.method, 'request');
      requests++;
      return pending == null ? allowRequest : await pending!.future;
    });
  });

  tearDown(() => messenger.setMockMethodCallHandler(channel, null));

  test('isGranted reports the grant without requesting', () async {
    final access = LocalNetworkAccess();
    expect(await access.isGranted(), isFalse);
    granted = true;
    expect(await access.isGranted(), isTrue);
    expect(checks, 2);
    expect(requests, 0);
  });

  test('concurrent grants share one request and recheck revocation', () async {
    final access = LocalNetworkAccess();
    pending = Completer<bool>();
    final ready = Future.wait(List.generate(6, (_) => access.ensureGranted()));
    await Future<void>.delayed(Duration.zero);
    expect(requests, 1);
    granted = true;
    pending!.complete(true);
    await ready;
    await access.ensureGranted();
    expect(requests, 1);
    granted = false;
    pending = null;
    allowRequest = false;
    await expectLater(
      access.ensureGranted(),
      throwsA(isA<LocalNetworkPermissionException>()),
    );
    expect(requests, 2);
    allowRequest = true;
    await access.ensureGranted();
    expect(requests, 3);
  });

  test('ensureGranted requests once and reports denial', () async {
    final access = LocalNetworkAccess();
    await access.ensureGranted();
    expect(requests, 1);
    granted = true;
    await access.ensureGranted();
    expect(requests, 1);
    granted = false;
    allowRequest = false;
    await expectLater(
      access.ensureGranted(),
      throwsA(isA<LocalNetworkPermissionException>()),
    );
    expect(requests, 2);
  });
}
