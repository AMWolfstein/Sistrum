import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

/// Hides the status bar for the app's setting and for screens that ask, so
/// neither brings it back while the other still wants it hidden.
abstract final class AppStatusBar {
  static const _channel = OptionalMethodChannel(
    'com.amwolfstein.sistrum/system_bars',
  );

  static bool _always = false;
  static int _holds = 0;
  static bool _sent = false;

  static bool get hidden => _always || _holds > 0;

  /// The setting: hidden in every screen.
  static void setAlwaysHidden(bool value) {
    _always = value;
    _apply();
  }

  /// A screen hides the bar until it calls [release].
  static void hold() {
    _holds++;
    _apply();
  }

  static void release() {
    if (_holds > 0) _holds--;
    _apply();
  }

  static void _apply() {
    final hide = hidden;
    if (hide == _sent) return;
    _sent = hide;
    unawaited(_channel.invokeMethod<void>('hideStatusBar', hide));
  }

  @visibleForTesting
  static void reset() {
    _always = false;
    _holds = 0;
    _sent = false;
  }
}
