import 'dart:math' show Random;

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mornye/models/album_track_order.dart';
import 'package:mornye/models/download_history.dart';
import 'package:mornye/providers/music_player_provider.dart';
import 'package:mornye/providers/library_song_reads.dart';
import 'package:mornye/providers/playback_provider.dart';
import 'package:mornye/services/history_database.dart';
import 'package:mornye/services/library_database.dart';

/// Plays one album whose tracks come from both Library sources.
Future<void> playMixedAlbum(
  WidgetRef ref,
  String key, {
  bool shuffle = false,
}) async {
  final controller = ref.read(musicPlayerControllerProvider);
  final items = await ref.read(libraryAlbumSongsProvider(key).future);
  final media = [
    for (final item in items)
      if (item.localItem case final local?)
        playableFromLocal(local)
      else if (item.historyItem case final history?)
        playableFromHistory(history),
  ];
  if (media.isEmpty) return;
  await controller.playAll(
    media,
    initialIndex: shuffle ? Random().nextInt(media.length) : 0,
  );
  if (shuffle) await controller.setShuffle(true);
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
