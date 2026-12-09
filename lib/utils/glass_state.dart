/// The last decision each glass surface made, kept in memory for the Log
/// Export. Nothing here is logged, timed or saved.
class GlassState {
  /// Keyed by surface and rendering path, so one surface that took two paths
  /// shows both. A rebuild replaces its entry, unless the glass is fading.
  static final latest = <(String, String), Map<String, Object?>>{};

  /// Where this launch took its runtime profile from.
  static String? profileSource;

  /// [strength] is how far the glass has come in, from 0 to 1. The strongest
  /// values stay, so a released lens does not report its last faint frame.
  static void record(
    String surface,
    String path,
    Map<String, Object?> values, {
    double strength = 1,
  }) {
    final key = (surface, path);
    if (strength < (_strength[key] ?? 0) && latest.containsKey(key)) return;
    _strength[key] = strength;
    latest[key] = values;
  }

  static final _strength = <(String, String), double>{};
}
