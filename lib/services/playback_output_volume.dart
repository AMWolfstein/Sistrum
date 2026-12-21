import 'package:flutter/foundation.dart';
import 'package:mornye/services/playback_deck.dart';
import 'package:mornye/utils/logger.dart';
import 'package:shared_preferences/shared_preferences.dart';

final _log = AppLogger('OutputVolume');

/// A saved percentage enables mobile PCM gain. With no preference, the
/// player slider controls the system and PCM starts at unity.
class FinePlayerVolume extends ValueNotifier<int?> {
  FinePlayerVolume() : super(null);

  static final instance = FinePlayerVolume();
  static const storageKey = 'fine_player_volume_percent';
  Future<void>? _restore;
  Future<void> _write = Future.value();
  bool _edited = false;

  Future<void> restore() => _restore ??= _load();

  Future<void> _load() async {
    try {
      final prefs = await SharedPreferences.getInstance();
      final saved = prefs.getInt(storageKey);
      if (!_edited && saved != null) _apply(saved.clamp(0, 100));
    } catch (error) {
      _log.w('Could not read fine player volume: $error');
    }
  }

  void _apply(int? percent) {
    playbackOutputVolume.value = (percent ?? 100) / 100;
    value = percent;
  }

  Future<void> setPercent(int? percent) {
    final next = percent?.clamp(0, 100);
    _edited = true;
    if (value == next) return _write;
    _apply(next);
    return _write = _write
        .then((_) async {
          if (value != next) return;
          final prefs = await SharedPreferences.getInstance();
          if (next == null) {
            await prefs.remove(storageKey);
          } else {
            await prefs.setInt(storageKey, next);
          }
        })
        .catchError(
          (Object error) => _log.w('Could not save fine player volume: $error'),
        );
  }
}
