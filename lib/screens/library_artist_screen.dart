import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:material_ui/material_ui.dart';
import 'package:sistrum/controllers/clickable_metadata.dart';
import 'package:sistrum/l10n/l10n.dart';
import 'package:sistrum/providers/settings_provider.dart';
import 'package:sistrum/screens/library_mix_screen.dart';
import 'package:sistrum/screens/sistrum_library_screen.dart';
import 'package:sistrum/theme/app_motion.dart';
import 'package:sistrum/utils/adaptive_layout.dart';
import 'package:sistrum/widgets/expressive_button.dart';
import 'package:sistrum/widgets/library_view_toggle.dart';

/// A Library artist: their albums, or every song of theirs, whichever view
/// was chosen last on an artist.
class LibraryArtistScreen extends ConsumerWidget {
  const LibraryArtistScreen({super.key, required this.artist});

  final String artist;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final songs = ref.watch(
      settingsProvider.select((s) => s.libraryArtistShowsSongs),
    );
    final toolbar = _ArtistToolbar(artist: artist, songs: songs);
    final motion = AppMotion.effects(
      context,
      const AppMotionSpec(Duration(milliseconds: 200), Curves.easeOut),
    );
    // The albums view lists each album with its songs; the switch and the
    // link stay in its toolbar.

    return AnimatedSwitcher(
      duration: motion.duration,
      switchInCurve: motion.curve,
      switchOutCurve: motion.leaving,
      child: songs
          ? LibraryMixScreen.artist(
              key: const ValueKey('library-artist-songs'),
              artist: artist,
              toolbar: toolbar,
            )
          : Scaffold(
              key: const ValueKey('library-artist-albums'),
              body: SistrumLibraryScreen(
                page: SistrumLibraryPage.albums,
                artist: artist,
                toolbar: toolbar,
                onOpenSection: (_) {},
              ),
            ),
    );
  }
}

/// The Albums | Songs switch of a Library artist, with the link to the
/// artist's page.
class _ArtistToolbar extends ConsumerWidget {
  const _ArtistToolbar({required this.artist, required this.songs});

  final String artist;
  final bool songs;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    final inset = 16 + wideListInset(context);
    return Padding(
      padding: EdgeInsets.fromLTRB(inset, 8, inset, 8),
      child: Row(
        children: [
          LibraryViewToggle(
            labels: [l10n.searchAlbums, l10n.searchSongs],
            selected: songs ? 1 : 0,
            onChanged: (index) => ref
                .read(settingsProvider.notifier)
                .setLibraryArtistShowsSongs(index == 1),
          ),
          Expanded(
            child: Align(
              alignment: AlignmentDirectional.centerEnd,
              child: ExpressiveButton(
                text: true,
                // This page is the offline fallback: it never opens itself.
                onPressed: () => navigateToArtist(
                  context,
                  artistName: artist,
                  libraryFallback: false,
                ),
                child: Text(
                  l10n.libraryArtistPage,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}
