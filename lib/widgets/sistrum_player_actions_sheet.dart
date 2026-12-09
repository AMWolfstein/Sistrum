import 'package:audio_service/audio_service.dart';
import 'package:cupertino_ui/cupertino_ui.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/providers/library_collections_provider.dart';
import 'package:sistrum/providers/music_player_provider.dart';
import 'package:sistrum/theme/sistrum_theme.dart';
import 'package:sistrum/widgets/sistrum_context_menu.dart';
import 'package:sistrum/widgets/player_kinds/player_kind_state.dart';

/// Navigation for the title/artist, separate from playback and file actions.
class SistrumPlayerNavigationMenu extends StatelessWidget {
  const SistrumPlayerNavigationMenu({super.key, required this.mediaItem});

  final MediaItem mediaItem;

  @override
  Widget build(BuildContext context) {
    return _SistrumPlayerMenuSurface(
      child: SistrumContextMenu(
        inheritSurface: true,
        clearGlass: true,
        dense: true,
        groups: [
          [
            if ((mediaItem.artist ?? '').trim().isNotEmpty)
              SistrumMenuAction(
                icon: CupertinoIcons.mic,
                label: context.l10n.sistrumGoToArtist,
                subtitle: mediaItem.artist,
                onPressed: () => Navigator.of(context).pop('artist'),
              ),
            if ((mediaItem.album ?? '').trim().isNotEmpty)
              SistrumMenuAction(
                icon: CupertinoIcons.square_stack,
                label: context.l10n.homeGoToAlbum,
                subtitle: mediaItem.album,
                onPressed: () => Navigator.of(context).pop('album'),
              ),
          ],
        ],
      ),
    );
  }
}

/// The own actions of a station, an episode or an audiobook file. Each pops
/// its name for the caller to carry out.
List<SistrumMenuAction> sistrumPlayerKindActions(
  BuildContext context,
  WidgetRef ref,
  MediaItem mediaItem,
  MediaKind kind,
) {
  final l10n = context.l10n;
  SistrumMenuAction action(
    String value,
    String label,
    IconData icon, {
    String? subtitle,
    bool selected = false,
  }) => SistrumMenuAction(
    icon: icon,
    label: label,
    subtitle: subtitle,
    selected: selected,
    onPressed: () => Navigator.of(context).pop(value),
  );
  if (kind.isLive) {
    final saved = ref.watch(
      playerStationFavoriteProvider(
        mediaCollectionOf(mediaItem) ?? mediaItem.id,
      ),
    );
    return [
      action(
        'stationFavorite',
        saved ? l10n.playerStationRemove : l10n.playerStationAdd,
        saved ? CupertinoIcons.star_fill : CupertinoIcons.star,
        selected: saved,
      ),
    ];
  }
  final book = kind == MediaKind.book;
  final owner = (mediaItem.artist ?? '').trim();
  return [
    book
        ? action('bookmark', l10n.playerAddBookmark, CupertinoIcons.bookmark)
        : action(
            'markPlayed',
            l10n.playerMarkPlayed,
            CupertinoIcons.checkmark_circle,
          ),
    action(
      book ? 'book' : 'show',
      book ? l10n.playerGoToBook : l10n.playerGoToShow,
      book ? CupertinoIcons.book : CupertinoIcons.antenna_radiowaves_left_right,
      subtitle: book || owner.isEmpty ? null : owner,
    ),
  ];
}

/// A floating menu that inherits the player's dark appearance.
class SistrumPlayerActionsSheet extends ConsumerWidget {
  const SistrumPlayerActionsSheet({
    super.key,
    required this.mediaItem,
    this.sleepTimerSubtitle,
    this.tempoSubtitle,
    this.volumeShown = true,
  });

  final MediaItem mediaItem;
  final String? sleepTimerSubtitle;

  /// The speed and pitch while either differs from normal.
  final String? tempoSubtitle;

  /// Whether the player shows its volume slider, which the menu toggles.
  final bool volumeShown;

  /// The menu of a station, episode or audiobook file: its own actions and
  /// the playback ones that apply, none of a song's.
  Widget _kindMenu(BuildContext context, WidgetRef ref, MediaKind kind) {
    final l10n = context.l10n;
    final playback = [
      _action(
        context,
        'equalizer',
        l10n.equalizerTitle,
        CupertinoIcons.slider_horizontal_3,
      ),
      if (kind.isSpoken)
        _action(
          context,
          'tempo',
          l10n.playbackTempoSpeed,
          CupertinoIcons.gauge,
          subtitle: tempoSubtitle,
        ),
      _action(
        context,
        'volume',
        volumeShown ? l10n.nowPlayingHideVolume : l10n.nowPlayingShowVolume,
        volumeShown ? CupertinoIcons.speaker_slash : CupertinoIcons.speaker_2,
      ),
      _action(
        context,
        'sleepTimer',
        l10n.nowPlayingSleepTimer,
        CupertinoIcons.moon_zzz,
        subtitle: sleepTimerSubtitle,
      ),
    ];
    return _SistrumPlayerMenuSurface(
      child: SistrumContextMenu(
        inheritSurface: true,
        clearGlass: true,
        dense: true,
        groups: [
          sistrumPlayerKindActions(context, ref, mediaItem, kind),
          playback,
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final kind = mediaKindOf(mediaItem);
    if (!kind.isSong) return _kindMenu(context, ref, kind);
    final track = ref.watch(playerCollectionTrackProvider(mediaItem)).value;
    final loved = ref.watch(
      libraryCollectionsProvider.select(
        (state) => track != null && state.isLoved(track),
      ),
    );
    return _SistrumPlayerMenuSurface(
      child: SistrumContextMenu(
        inheritSurface: true,
        clearGlass: true,
        dense: true,
        quickActions: [
          _action(
            context,
            'favorite',
            loved
                ? context.l10n.sistrumFavorited
                : context.l10n.sistrumFavorite,
            CupertinoIcons.star_fill,
            selected: loved,
          ),
          _action(
            context,
            'share',
            context.l10n.trackMetadataShare,
            CupertinoIcons.share_solid,
          ),
        ],
        groups: [
          [
            _action(
              context,
              'playlist',
              context.l10n.collectionAddToPlaylist,
              CupertinoIcons.text_badge_plus,
            ),
          ],
          [
            if ((mediaItem.album ?? '').trim().isNotEmpty)
              _action(
                context,
                'album',
                context.l10n.homeGoToAlbum,
                CupertinoIcons.square_stack,
                subtitle: mediaItem.album,
              ),
            if ((mediaItem.artist ?? '').trim().isNotEmpty)
              _action(
                context,
                'artist',
                context.l10n.sistrumGoToArtist,
                CupertinoIcons.mic,
                subtitle: mediaItem.artist,
              ),
            _action(
              context,
              'details',
              context.l10n.nowPlayingDetails,
              CupertinoIcons.info,
            ),
            _action(
              context,
              'shareLyrics',
              context.l10n.lyricsShareTitle,
              CupertinoIcons.quote_bubble,
            ),
          ],
          [
            _action(
              context,
              'equalizer',
              context.l10n.equalizerTitle,
              CupertinoIcons.slider_horizontal_3,
            ),
            _action(
              context,
              'tempo',
              context.l10n.playbackTempoTitle,
              CupertinoIcons.gauge,
              subtitle: tempoSubtitle,
            ),
            _action(
              context,
              'volume',
              volumeShown
                  ? context.l10n.nowPlayingHideVolume
                  : context.l10n.nowPlayingShowVolume,
              volumeShown
                  ? CupertinoIcons.speaker_slash
                  : CupertinoIcons.speaker_2,
            ),
            _action(
              context,
              'sleepTimer',
              context.l10n.nowPlayingSleepTimer,
              CupertinoIcons.moon_zzz,
              subtitle: sleepTimerSubtitle,
            ),
            _action(
              context,
              'external',
              context.l10n.nowPlayingOpenInExternalPlayer,
              CupertinoIcons.arrow_up_right_square,
            ),
          ],
        ],
      ),
    );
  }

  SistrumMenuAction _action(
    BuildContext context,
    String value,
    String label,
    IconData icon, {
    String? subtitle,
    bool selected = false,
  }) => SistrumMenuAction(
    icon: icon,
    label: label,
    subtitle: subtitle,
    selected: selected,
    onPressed: () => Navigator.of(context).pop(value),
  );
}

/// The player is dark in both themes, and so are its menus. Their glass is
/// clear (`clearGlass`): the page behind colours it, as it colours the rest
/// of the player, instead of a tint taken from the cover's average.
class _SistrumPlayerMenuSurface extends StatelessWidget {
  const _SistrumPlayerMenuSurface({required this.child});

  final Widget child;

  @override
  Widget build(BuildContext context) => Theme(
    data: SistrumTheme.fromContext(context, brightness: Brightness.dark),
    child: child,
  );
}
