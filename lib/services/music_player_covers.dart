part of 'music_player_service.dart';

/// A song's own artwork from the user's track artwork folder, shown on the
/// player and queue in place of its normal cover.
class _MusicCovers {
  _MusicCovers(this.handler);

  final MusicPlayerHandler handler;

  MediaItem original(MediaItem item) {
    if (item.extras?['trackArtwork'] != true) return item;
    final extras = {...?item.extras};
    final uri = extras.remove('originalArtUri') as String?;
    extras.remove('trackArtwork');
    extras.remove('trackArtworkAnimation');
    return item.copyWith(
      artUri: uri == null ? null : Uri.parse(uri),
      extras: extras,
    );
  }

  void publish(MediaItem item) {
    final source = item.extras?['source'] as String?;
    final art = source != null && mediaKindOf(item).isSong
        ? TrackArtworkFolder.instance.ready(
            source,
            item.title,
            item.artist ?? '',
            item.album ?? '',
          )
        : null;
    handler.mediaItem.add(
      art == null
          ? item
          : item.copyWith(
              artUri: Uri.file(art.poster),
              extras: {
                ...?item.extras,
                'trackArtwork': true,
                'originalArtUri': ?item.artUri?.toString(),
                'trackArtworkAnimation': ?art.animation,
              },
            ),
    );
  }

  void refreshTrackArtwork() {
    final item = handler.mediaItem.value;
    if (handler._disposed || item == null || !mediaKindOf(item).isSong) return;
    final source = item.extras?['source'] as String?;
    if (source == null) return;
    final lookup = TrackArtworkFolder.instance.resolve(
      source,
      item.title,
      item.artist ?? '',
      item.album ?? '',
    );
    if (lookup == null) {
      if (item.extras?['trackArtwork'] == true) publish(original(item));
      return;
    }
    unawaited(
      lookup.then((art) {
        final current = handler.mediaItem.value;
        if (handler._disposed ||
            current == null ||
            current.extras?['source'] != source) {
          return;
        }
        if (art != null || current.extras?['trackArtwork'] == true) {
          publish(original(current));
        }
      }),
    );
  }
}
