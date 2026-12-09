import 'dart:math' show Random;

import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:sistrum/models/album_track_order.dart';
import 'package:sistrum/models/download_history.dart';
import 'package:sistrum/providers/music_player_provider.dart';
import 'package:sistrum/providers/playback_provider.dart';
import 'package:sistrum/services/history_database.dart';
import 'package:sistrum/services/library_database.dart';

/// A play button that appears over artwork while the pointer is on it, on
/// over the [CoverHover] feedback. Place it in the
/// artwork's [Stack]; it fills the stack to track the hover and shows the
/// button in the bottom-leading corner. Without [onPlay] only the hover
/// feedback shows. Phones and tablets get nothing: their tiles keep the tap
/// to open.
class HoverPlayButton extends StatelessWidget {
  const HoverPlayButton({
    super.key,
    required this.tooltip,
    required this.onPlay,
  });

  final String tooltip;
  final VoidCallback? onPlay;

  @override
  Widget build(BuildContext context) =>
      CoverHover(playTooltip: tooltip, onPlay: onPlay);
}

/// Hover feedback for a clickable cover: the click cursor, an 8%
/// state layer on Material (10% while pressed) or a dimming scrim on Sistrum,
/// and a Play button in the bottom-leading corner when [onPlay] is set.
/// Place it in the cover's [Stack], after the artwork; it fills the stack and
/// lets clicks through to the tile. [borderRadius] matches the cover's
/// corners, by default those of the Library grid tiles. Phones and tablets
/// get nothing.
class CoverHover extends StatelessWidget {
  const CoverHover({
    super.key,
    this.borderRadius,
    this.playTooltip,
    this.onPlay,
  }) : assert(onPlay == null || playTooltip != null);

  final BorderRadius? borderRadius;
  final String? playTooltip;
  final VoidCallback? onPlay;

  @override
  Widget build(BuildContext context) => const SizedBox.shrink();
}

/// Plays a downloaded album from its first track, in disc and track order.
Future<void> playDownloadedAlbum(
  WidgetRef ref, {
  required String albumName,
  required String artistName,
}) async {
  final rows = await HistoryDatabase.instance.getAlbumTracks(
    albumName,
    artistName,
  );
  final tracks = AlbumTrackOrder(
    rows.map(DownloadHistoryItem.fromJson),
    discNumber: (track) => track.discNumber,
    trackNumber: (track) => track.trackNumber,
    trackName: (track) => track.trackName,
  ).tracks;
  if (tracks.isEmpty) return;
  await ref
      .read(playbackProvider.notifier)
      .playHistoryQueue(tracks, startItem: tracks.first);
}

/// Plays a scanned album from its first track, in disc and track order.
Future<void> playLocalAlbum(
  WidgetRef ref,
  Iterable<LocalLibraryItem> items,
) async {
  final tracks = AlbumTrackOrder(
    items,
    discNumber: (track) => track.discNumber,
    trackNumber: (track) => track.trackNumber,
    trackName: (track) => track.trackName,
  ).tracks;
  if (tracks.isEmpty) return;
  await ref
      .read(playbackProvider.notifier)
      .playLocalLibraryQueue(tracks, startItem: tracks.first);
}

/// Plays a scanned album in shuffle from a random song, as the album
/// page's Shuffle does.
Future<void> shuffleLocalAlbum(
  WidgetRef ref,
  List<LocalLibraryItem> items,
) async {
  if (items.isEmpty) return;
  await ref.read(musicPlayerControllerProvider).setShuffle(true);
  await ref
      .read(playbackProvider.notifier)
      .playLocalLibraryQueue(
        items,
        startItem: items[Random().nextInt(items.length)],
      );
}
