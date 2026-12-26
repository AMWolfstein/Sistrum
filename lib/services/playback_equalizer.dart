import 'package:flutter/foundation.dart';
import 'package:mornye/models/equalizer_settings.dart';

/// Shared by every playback deck.
final playbackEqualizer = ValueNotifier<EqualizerSettings>(
  const EqualizerSettings(),
);

/// A native error is surfaced in the editor rather than claiming EQ is active.
final playbackEqualizerError = ValueNotifier<String?>(null);

final _errors = <String, String>{};

/// The settings accepted by an engine, cleared if that engine reports an error.
final _applied = <String, EqualizerSettings>{};

bool equalizerApplied(String playerId) =>
    playbackEqualizer.value.enabled &&
    _applied[playerId] == playbackEqualizer.value;

void reportAppliedEqualizer(String playerId, EqualizerSettings? settings) {
  if (settings == null || !settings.enabled) {
    _applied.remove(playerId);
  } else {
    _applied[playerId] = settings;
  }
}

void reportEqualizerError(String playerId, String? error) {
  if (error == null) {
    _errors.remove(playerId);
  } else {
    _errors[playerId] = error;
    _applied.remove(playerId);
  }
  playbackEqualizerError.value = _errors.isEmpty ? null : _errors.values.first;
}
