import 'dart:async';
import 'dart:io';

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mornye/services/cast_output.dart';
import 'package:mornye/services/system_volume_service.dart';
import 'package:volume_controller/volume_controller.dart';
import 'package:mornye/services/playback_output_volume.dart';

bool get fineVolumeAvailable => Platform.isAndroid;

bool get useFineVolume =>
    FinePlayerVolume.instance.value != null && !CastOutput.instance.connected;

final fineVolumeProvider = StreamProvider.autoDispose<int?>((ref) {
  final control = FinePlayerVolume.instance;
  if (fineVolumeAvailable) unawaited(control.restore());
  return Stream<int?>.multi((listener) {
    void changed() => listener.add(useFineVolume ? control.value : null);
    control.addListener(changed);
    CastOutput.instance.addListener(changed);
    changed();
    listener.onCancel = () {
      control.removeListener(changed);
      CastOutput.instance.removeListener(changed);
    };
  });
});

/// A single shared subscription for the visible player, including hardware
/// volume-button changes. This controls system volume, not ReplayGain gain.
/// Desktop controls the in-app output gain of every deck instead.
final systemVolumeProvider = StreamProvider.autoDispose<double>(
  (ref) => SystemVolumeService.instance.changes,
);

final systemVolumeWriterProvider = Provider<Future<void> Function(double)>((
  ref,
) {
  return (value) {
    final volume = VolumeController.instance;
    volume.showSystemUI = false;
    return volume.setVolume(value.clamp(0, 1));
  };
});
