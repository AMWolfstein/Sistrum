import 'dart:io' show Platform;

/// Platform label sent with native data jobs: `android` on a phone and
/// `host` elsewhere. The native backend applies Android SAF keys only for the
/// exact `android` value, so host paths pass through unchanged. It is never
/// stored in backups.
String nativePlatformName() {
  if (Platform.isAndroid) return 'android';

  return 'host';
}
