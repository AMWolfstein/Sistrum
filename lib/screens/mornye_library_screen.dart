import 'dart:async';

import 'package:flutter/physics.dart';
import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:mornye/controllers/clickable_metadata.dart';
import 'package:mornye/controllers/open_audio_controller.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/models/home_pin.dart';
import 'package:mornye/models/library_layout.dart';
import 'package:mornye/models/unified_library_item.dart';
import 'package:mornye/providers/download_queue_provider.dart';
import 'package:mornye/providers/library_browse_provider.dart';
import 'package:mornye/providers/library_genres_provider.dart';
import 'package:mornye/providers/library_source_provider.dart';
import 'package:mornye/providers/local_library_provider.dart';
import 'package:mornye/providers/music_player_provider.dart';
import 'package:mornye/providers/settings_provider.dart';
import 'package:mornye/routes/mornye_zoom_route.dart';
import 'package:mornye/widgets/album_related_shelves.dart'
    show openLibraryAlbum;
import 'package:mornye/providers/library_song_reads.dart';
import 'package:mornye/screens/library_artist_screen.dart';
import 'package:mornye/screens/library_directory_screen.dart';
import 'package:mornye/screens/library_mix_screen.dart';
import 'package:mornye/screens/listening_rewind_screen.dart';
import 'package:mornye/services/album_completeness.dart';
import 'package:mornye/services/downloaded_embedded_cover_resolver.dart';
import 'package:mornye/services/library_database.dart';
import 'package:mornye/theme/app_motion.dart';
import 'package:mornye/theme/app_tokens.dart';
import 'package:mornye/utils/adaptive_layout.dart';
import 'package:mornye/utils/library_source_options.dart';
import 'package:mornye/utils/nav_bar_inset.dart';
import 'package:mornye/widgets/app_bottom_sheet.dart';
import 'package:mornye/widgets/app_icon.dart';
import 'package:mornye/widgets/app_loading_indicator.dart';
import 'package:mornye/widgets/open_audio_button.dart';
import 'package:mornye/widgets/app_refresh_indicator.dart';
import 'package:mornye/widgets/app_search_field.dart';
import 'package:mornye/widgets/app_sliver_header.dart';
import 'package:mornye/widgets/app_snack_bar.dart';
import 'package:mornye/widgets/desktop/context_menu.dart';
import 'package:mornye/widgets/desktop/hover_play_button.dart';
import 'package:mornye/widgets/expressive_button.dart';
import 'package:mornye/widgets/cached_cover_image.dart';
import 'package:mornye/widgets/home_pin_action.dart';
import 'package:mornye/widgets/library_artist_picture.dart';
import 'package:mornye/widgets/local_library_artwork_builder.dart';
import 'package:mornye/widgets/library_search_results.dart';
import 'package:mornye/widgets/library_source_note.dart';
import 'package:mornye/widgets/library_selection_playback_actions.dart'
    show enqueueLibraryItemsWithFeedback;
import 'package:mornye/widgets/playlist_picker_sheet.dart';
import 'package:mornye/widgets/song_share_sheet.dart' show showSongShare;
import 'package:mornye/widgets/mornye_library_sections.dart';
import 'package:mornye/widgets/scaled_drag_proxy.dart';
import 'package:mornye/widgets/sliver_layout_info_builder.dart';

/// [recent] is the desktop's Library root: albums by when they were added,
/// in periods, as the reference app's Recently Added.
enum MornyeLibraryPage { overview, albums, artists, genres, recent }

/// One of Recently Added's periods and its albums, newest first.
typedef _AddedPeriod = ({String name, List<LibraryBrowseEntry> rows});

class MornyeLibraryScreen extends ConsumerStatefulWidget {
  const MornyeLibraryScreen({
    super.key,
    required this.onOpenSection,
    this.page = MornyeLibraryPage.overview,
    this.artist,
    this.toolbar,
  });

  final ValueChanged<String> onOpenSection;
  final MornyeLibraryPage page;
  final String? artist;

  /// Shown above the albums of [artist] in place of the Artist Page link.
  final Widget? toolbar;

  @override
  ConsumerState<MornyeLibraryScreen> createState() =>
      _MornyeLibraryScreenState();
}

class _MornyeLibraryScreenState extends ConsumerState<MornyeLibraryScreen>
    with TickerProviderStateMixin {
  final _scroll = ScrollController();
  final _search = TextEditingController();

  /// From 0 at rest to 1 while the overview's rows are edited.
  late final AnimationController _edit = AnimationController(vsync: this);
  late final Animation<double> _restShown = ReverseAnimation(_edit);

  /// The header's swap to Done, on the glass morph spring.
  late final AnimationController _editHeader = AnimationController.unbounded(
    vsync: this,
  );
  bool _editing = false;
  Timer? _debounce;
  bool _showSearch = false;
  String? _completeness;
  String _query = '';
  late String _sort;
  List<LibraryBrowseEntry> _rows = const [];
  bool _loading = true;
  bool _hasMore = false;

  /// The wide album a press selected, ringed in the accent color.
  String? _selectedAlbum;

  bool get _overview => widget.page == MornyeLibraryPage.overview;
  bool get _artists => widget.page == MornyeLibraryPage.artists;
  bool get _genres => widget.page == MornyeLibraryPage.genres;
  bool get _recent => widget.page == MornyeLibraryPage.recent;

  /// Recently Added's period headings after the first, whose name the
  /// toolbar shows; [_topPeriod] is the one scrolled under the toolbar.
  final _periodKeys = <GlobalKey>[];
  int _topPeriod = 0;
  bool _topPeriodQueued = false;

  /// The overview on phones and tablets, whose rows can be edited. Desktop
  /// lists its sections in the sidebar and keeps the plain overview.
  bool get _phoneOverview => _overview;

  /// Whether the edit rows show, including on their way in or out.
  bool get _editShown => _editing || _edit.value > 0;

  /// Albums and Artists follow the Library's source choice. An artist's
  /// own albums, Recently Added and the overview's shelf show every source.
  bool get _followsSource =>
      widget.artist == null &&
      (_artists || widget.page == MornyeLibraryPage.albums);
  String? get _source =>
      _followsSource ? ref.read(librarySourceProvider) : null;
  LibraryBrowseRequest get _request => (
    artists: _artists,
    artist: widget.artist,
    search: _query,
    sort: _sort,
    limit: 40,
    completeness: _completeness,
    source: _source,
  );

  @override
  void initState() {
    super.initState();
    _sort = _overview || _recent
        ? 'latest'
        : _artists || _genres
        ? 'a-z'
        : ref.read(settingsProvider).libraryAlbumSortMode;
    _scroll.addListener(() {
      if (_recent) _queueTopPeriod();
      // Genres arrive in one read.
      if (_hasMore &&
          _scroll.position.extentAfter < 500 &&
          !_loading &&
          !_genres &&
          !_editing &&
          !(_overview && _query.isNotEmpty)) {
        unawaited(
          ref.read(libraryBrowseProvider(_request).notifier).loadMore(),
        );
      }
    });
  }

  /// Finds the top period once the scrolled frame is laid out; until then
  /// the headings still sit where the last frame put them.
  void _queueTopPeriod() {
    if (_topPeriodQueued) return;
    _topPeriodQueued = true;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      _topPeriodQueued = false;
      if (mounted) _findTopPeriod();
    });
  }

  /// The last period whose heading has gone under the toolbar band.
  void _findTopPeriod() {
    final view = context.findRenderObject();
    var top = 0;
    for (var i = _periodKeys.length - 1; i > 0; i--) {
      final heading = _periodKeys[i].currentContext?.findRenderObject();
      if (view is! RenderBox || heading is! RenderBox || !heading.attached) {
        continue;
      }
      final y = heading.localToGlobal(Offset.zero, ancestor: view).dy;
      if (y < 0) {
        top = i;
        break;
      }
    }
    if (top != _topPeriod) setState(() => _topPeriod = top);
  }

  @override
  void dispose() {
    _debounce?.cancel();
    _edit.dispose();
    _editHeader.dispose();
    _scroll.dispose();
    _search.dispose();
    super.dispose();
  }

  /// Enters or leaves editing the overview's rows. Every change is saved as
  /// it is made, so leaving only hides the unchecked rows.
  void _setEditing(bool editing) {
    if (_editing == editing) return;
    if (editing) FocusManager.instance.primaryFocus?.unfocus();
    setState(() => _editing = editing);
    final target = editing ? 1.0 : 0.0;
    final still = MediaQuery.disableAnimationsOf(context);
    for (final (controller, spring) in [
      (_edit, MornyeMotion.standardSpring),
      (_editHeader, MornyeMotion.glassMorphSpring),
    ]) {
      if (still) {
        controller.value = target;
        continue;
      }
      controller
          .animateWith(
            SpringSimulation(
              spring,
              controller.value,
              target,
              controller.velocity,
              snapToEnd: true,
            ),
          )
          .whenCompleteOrCancel(() {
            // Drops the rows that left and brings back what editing hid.
            if (mounted && identical(controller, _edit)) setState(() {});
          });
    }
    // The rows sit at the top; what editing hides lies below them.
    if (editing && _scroll.hasClients && _scroll.offset > 0) {
      final motion = AppMotion.surface(context);
      if (motion.duration == Duration.zero) {
        _scroll.jumpTo(0);
      } else {
        unawaited(
          _scroll.animateTo(0, duration: motion.duration, curve: motion.curve),
        );
      }
    }
  }

  void _toggleSection(LibrarySection section) {
    final layout = ref.read(settingsProvider).libraryLayout;
    final shown = layout.shows(section);
    // The overview keeps at least one row.
    if (shown && layout.sections.where(layout.shows).length <= 1) return;
    ref
        .read(settingsProvider.notifier)
        .setLibraryLayout(layout.withVisible(section, !shown));
  }

  void _moveSection(int from, int to) {
    final layout = ref.read(settingsProvider).libraryLayout;
    final sections = layout.sections;
    sections.insert(to, sections.removeAt(from));
    ref
        .read(settingsProvider.notifier)
        .setLibraryLayout(layout.withOrder(sections));
  }

  (IconData, String) _sectionLook(LibrarySection section) => switch (section) {
    LibrarySection.playlists => (
      Icons.queue_music,
      context.l10n.searchPlaylists,
    ),
    LibrarySection.artists => (Icons.mic_none, context.l10n.searchArtists),
    LibrarySection.albums => (Icons.album_outlined, context.l10n.searchAlbums),
    LibrarySection.songs => (
      Icons.music_note_outlined,
      context.l10n.searchSongs,
    ),
    LibrarySection.genres => (
      Icons.category_outlined,
      context.l10n.libraryGenres,
    ),
    LibrarySection.folders => (
      Icons.folder_outlined,
      context.l10n.libraryFolders,
    ),
    LibrarySection.downloads => (
      Icons.download_for_offline_outlined,
      context.l10n.libraryDownloads,
    ),
  };

  void _openSection(LibrarySection section) => switch (section) {
    LibrarySection.playlists => widget.onOpenSection('playlists'),
    LibrarySection.artists => _openPage(MornyeLibraryPage.artists),
    LibrarySection.albums => _openPage(MornyeLibraryPage.albums),
    LibrarySection.songs => widget.onOpenSection('all'),
    LibrarySection.genres => _openPage(MornyeLibraryPage.genres),
    LibrarySection.folders => unawaited(
      pushPage<void>(context, (_) => const LibraryDirectoryScreen()),
    ),
    LibrarySection.downloads => widget.onOpenSection('downloads'),
  };

  /// The overview's rows: the person's sections, every one while editing,
  /// then Open audio, which editing sets aside.
  List<Widget> _buildSectionSlivers(double listInset) {
    final colors = Theme.of(context).colorScheme;
    final layout = ref.watch(settingsProvider.select((s) => s.libraryLayout));
    final sections = _editShown ? layout.sections : layout.shownSections;
    final padding = EdgeInsets.symmetric(
      horizontal:
          mornyePageMargin() - MornyeLibrarySectionRow.padding + listInset,
    );
    return [
      SliverPadding(
        padding: padding,
        sliver: SliverReorderableList(
          proxyDecorator: (child, index, animation) => ScaledDragProxy(
            animation: animation,
            child: Material(
              color: colors.surfaceContainerHigh,
              borderRadius: BorderRadius.circular(12),
              child: child,
            ),
          ),
          itemCount: sections.length,
          onReorderStart: (_) => HapticFeedback.selectionClick(),
          onReorderItem: _moveSection,
          itemBuilder: (context, index) {
            final section = sections[index];
            final (icon, label) = _sectionLook(section);
            Widget row({int badge = 0}) => MornyeLibrarySectionRow(
              index: index,
              icon: icon,
              label: label,
              edit: _edit,
              editing: _editing,
              checked: layout.shows(section),
              badge: badge,
              onOpen: () => _openSection(section),
              onToggle: () => _toggleSection(section),
              onMoveUp: index > 0 ? () => _moveSection(index, index - 1) : null,
              onMoveDown: index < sections.length - 1
                  ? () => _moveSection(index, index + 1)
                  : null,
            );
            if (section != LibrarySection.downloads) {
              return KeyedSubtree(key: ValueKey(section), child: row());
            }
            return Consumer(
              key: ValueKey(section),
              builder: (context, ref, _) => row(
                badge: ref.watch(
                  downloadQueueLookupProvider.select(
                    (s) => s.notCompletedItemIds.length,
                  ),
                ),
              ),
            );
          },
        ),
      ),
      // Plays files without adding them to the Library; not a section.
      SliverPadding(
        padding: padding.copyWith(bottom: 20),
        sliver: SliverToBoxAdapter(
          child: Consumer(
            builder: (rowContext, ref, _) => MornyeLibrarySectionRow(
              index: 0,
              icon: Icons.folder_open_outlined,
              label: context.l10n.openAudio,
              edit: _edit,
              editing: _editing,
              editable: false,
              onOpen: ref.watch(openAudioControllerProvider)
                  ? null
                  : () => showOpenAudioMenu(rowContext, ref),
            ),
          ),
        ),
      ),
    ];
  }

  void _searchChanged(String value) {
    _debounce?.cancel();
    _debounce = Timer(const Duration(milliseconds: 300), () {
      if (!mounted || _query == value.trim()) return;
      setState(() {
        _query = value.trim();
        _rows = const [];
      });
    });
  }

  /// Shows or hides the search field; hiding it also ends the search.
  void _toggleSearch() {
    if (!_showSearch) {
      setState(() => _showSearch = true);
      return;
    }
    _debounce?.cancel();
    _search.clear();
    setState(() {
      _showSearch = false;
      if (_query.isNotEmpty) {
        _query = '';
        _rows = const [];
      }
    });
  }

  void _openPage(MornyeLibraryPage page) {
    pushPage<void>(
      context,
      (_) => Scaffold(
        body: MornyeLibraryScreen(
          page: page,
          onOpenSection: widget.onOpenSection,
        ),
      ),
    );
  }

  void _openArtist(String artist) =>
      pushPage<void>(context, (_) => LibraryArtistScreen(artist: artist));

  /// The Library's genres whose name holds the search text.
  LibraryBrowseState _genreRows(List<LibraryBrowseEntry> genres) {
    final query = LibraryDatabase.normalizeLookupText(_query);
    return LibraryBrowseState(
      query.isEmpty
          ? genres
          : [
              for (final genre in genres)
                if (LibraryDatabase.normalizeLookupText(
                  genre.name,
                ).contains(query))
                  genre,
            ],
      hasMore: false,
    );
  }

  Future<void> _openAlbum(LibraryBrowseEntry entry) =>
      openLibraryAlbum(context, entry);

  Future<List<LocalLibraryItem>> _loadLocalAlbum(
    LibraryBrowseEntry entry,
  ) async {
    final rows = await LibraryDatabase.instance.getQueueLocalAlbumTracksByKey(
      entry.key,
    );
    return rows.map(LocalLibraryItem.fromJson).toList(growable: false);
  }

  Future<void> _chooseSort(BuildContext buttonContext) async {
    final options = [
      ('a-z', context.l10n.searchSortTitleAZ, Icons.sort_by_alpha),
      ('latest', context.l10n.libraryRecentlyAdded, Icons.schedule),
      if (!_artists) ...[
        (
          'year-asc',
          context.l10n.libraryFilterSortYearAsc,
          Icons.event_outlined,
        ),
        (
          'year-desc',
          context.l10n.libraryFilterSortYearDesc,
          Icons.event_outlined,
        ),
        (
          'size-desc',
          context.l10n.libraryFilterSortSizeLargest,
          Icons.storage_outlined,
        ),
        (
          'size-asc',
          context.l10n.libraryFilterSortSizeSmallest,
          Icons.storage_outlined,
        ),
      ],
    ];
    final selected = await showAppBottomSheet<String>(
      context: context,
      builder: (context) => Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          for (final option in options)
            ListTile(
              title: Text(option.$2),
              selected: _sort == option.$1,
              selectedColor: Theme.of(context).colorScheme.onSurface,
              trailing: _sort == option.$1 ? const Icon(Icons.check) : null,
              onTap: () => Navigator.pop(context, option.$1),
            ),
        ],
      ),
    );
    if (!mounted || selected == null || selected == _sort) return;
    if (!_artists && !_overview) {
      ref.read(settingsProvider.notifier).setLibraryAlbumSortMode(selected);
    }
    setState(() {
      _sort = selected;
      _rows = const [];
    });
    _scroll.jumpTo(0);
  }

  Future<void> _chooseCompleteness(BuildContext buttonContext) async {
    final options = [
      ('', context.l10n.libraryFilterAll, Icons.album_outlined),
      (
        incompleteAlbumFilter,
        context.l10n.libraryFilterIncompleteAlbums,
        Icons.rule,
      ),
      (
        unknownAlbumCompletenessFilter,
        context.l10n.libraryAlbumCompletenessUnknown,
        Icons.help_outline,
      ),
    ];
    final selected = await showAppBottomSheet<String>(
      context: context,
      builder: (context) => Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          for (final option in options)
            ListTile(
              title: Text(option.$2),
              selected: (_completeness ?? '') == option.$1,
              selectedColor: Theme.of(context).colorScheme.onSurface,
              trailing: (_completeness ?? '') == option.$1
                  ? const Icon(Icons.check)
                  : null,
              onTap: () => Navigator.pop(context, option.$1),
            ),
        ],
      ),
    );
    if (!mounted || selected == null || selected == (_completeness ?? '')) {
      return;
    }
    setState(() {
      _completeness = selected.isEmpty ? null : selected;
      _rows = const [];
    });
    _scroll.jumpTo(0);
  }

  /// Albums' filters: the Library's source, which Songs, Artists and the
  /// search share, then the albums to show. Each applies on tap.
  Future<void> _chooseFilters(BuildContext buttonContext) async {
    final l10n = context.l10n;
    final sources = readLibrarySourceOptions(context, ref);
    final source = ref.read(librarySourceProvider);
    final completeness = _completeness ?? '';
    final albums = [
      ('', l10n.libraryFilterAll, Icons.album_outlined),
      (incompleteAlbumFilter, l10n.libraryFilterIncompleteAlbums, Icons.rule),
      (
        unknownAlbumCompletenessFilter,
        l10n.libraryAlbumCompletenessUnknown,
        Icons.help_outline,
      ),
    ];
    // (true, value) picks a source, (false, value) the albums to show.
    final selected = await showAppScrollableBottomSheet<(bool, String?)>(
      context: context,
      title: l10n.libraryFilterTitle,
      builder: (sheetContext, controller) {
        Widget heading(String text) => Padding(
          padding: EdgeInsets.fromLTRB(
            sheetContext.tokens.gapXl,
            12,
            sheetContext.tokens.gapXl,
            4,
          ),
          child: Text(
            text,
            style: Theme.of(
              sheetContext,
            ).textTheme.titleSmall?.copyWith(fontWeight: FontWeight.w600),
          ),
        );
        return SingleChildScrollView(
          key: const ValueKey('library-album-filters'),
          controller: controller,
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              heading(l10n.libraryFilterSource),
              AppSheetOptions(
                children: [
                  for (final option in sources)
                    if (option.available)
                      AppSheetOption.choice(
                        title: Text(option.label),
                        selected: option.value == source,
                        onTap: () =>
                            Navigator.pop(sheetContext, (true, option.value)),
                      )
                    else
                      AppSheetOption(
                        title: Text(option.label),
                        subtitle: Text(l10n.librarySourceNotAvailable),
                        enabled: false,
                      ),
                ],
              ),
              heading(l10n.historyFilterAlbums),
              AppSheetOptions(
                children: [
                  for (final option in albums)
                    AppSheetOption.choice(
                      title: Text(option.$2),
                      selected: option.$1 == completeness,
                      onTap: () =>
                          Navigator.pop(sheetContext, (false, option.$1)),
                    ),
                ],
              ),
            ],
          ),
        );
      },
    );
    if (!mounted || selected == null) return;
    final (isSource, value) = selected;
    if (isSource) {
      // The listener in build starts the list over.
      ref.read(librarySourceProvider.notifier).choose(value);
      return;
    }
    if (value == null || value == completeness) return;
    setState(() {
      _completeness = value.isEmpty ? null : value;
      _rows = const [];
    });
    _scroll.jumpTo(0);
  }

  Widget _buildCompletenessBadge(AlbumCompleteness completeness) {
    final colors = Theme.of(context).colorScheme;
    final expected = completeness.expected;
    final label = completeness.status == 'unknown'
        ? context.l10n.libraryAlbumCompletenessUnknown
        : expected == null
        ? context.l10n.libraryFilterIncompleteAlbums
        : context.l10n.libraryAlbumMissingTracks(
            completeness.present,
            expected,
            expected - completeness.present,
          );
    return Tooltip(
      message: label,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
        decoration: BoxDecoration(
          color: colors.surfaceContainerHigh,
          borderRadius: BorderRadius.circular(12),
        ),
        child: Text(
          completeness.badge,
          style: TextStyle(
            color: colors.onSurface,
            fontSize: 12,
            fontWeight: FontWeight.bold,
          ),
        ),
      ),
    );
  }

  /// [rows] newest first, split into the periods Recently Added heads them
  /// with: the past month, three, six and twelve months, then each year.
  List<_AddedPeriod> _addedPeriods(List<LibraryBrowseEntry> rows) {
    final l10n = context.l10n;
    final now = DateTime.now();
    DateTime monthsBack(int months) =>
        DateTime(now.year, now.month - months, now.day);
    final windows = [
      (monthsBack(1), l10n.libraryAddedThisMonth),
      for (final months in const [3, 6, 12])
        (monthsBack(months), l10n.libraryAddedLastMonths(months)),
    ];
    final periods = <_AddedPeriod>[];
    for (final row in rows) {
      final added = row.addedAt;
      final name = added == null
          ? null
          : windows.where((w) => !added.isBefore(w.$1)).firstOrNull?.$2 ??
                '${added.year}';
      // An album with no known time joins the period before it.
      if (periods.isEmpty || (name != null && periods.last.name != name)) {
        periods.add((name: name ?? l10n.libraryRecentlyAdded, rows: [row]));
      } else {
        periods.last.rows.add(row);
      }
    }
    while (_periodKeys.length < periods.length) {
      _periodKeys.add(GlobalKey());
    }
    return periods;
  }

  /// A period's name over its covers, 17pt bold as the reference's.
  /// Measured: its capitals 290.5pt under the covers above, 51pt over the
  /// next covers.
  /// [key] marks the name itself, so the toolbar takes it over once the
  /// name reaches the band.
  Widget _buildPeriodHeading(String name, double listInset, Key key) => Padding(
    padding: EdgeInsetsDirectional.fromSTEB(
      33.5 + listInset,
      19.5,
      33.5 + listInset,
      33.5,
    ),
    child: Semantics(
      header: true,
      child: Text(
        name,
        key: key,
        style: Theme.of(context).textTheme.titleLarge?.copyWith(
          fontSize: 17,
          fontWeight: FontWeight.bold,
          color: Theme.of(context).brightness == Brightness.dark
              ? Colors.white
              : null,
        ),
      ),
    ),
  );

  /// Album covers in a grid. Desktop covers start [top] under the toolbar
  /// band or a period's name.
  Widget _buildAlbumGrid(
    List<LibraryBrowseEntry> rows,
    ColorScheme colors,
    double listInset, {
    double top = 30,
  }) => SliverPadding(
    padding: EdgeInsets.symmetric(horizontal: mornyePageMargin() + listInset),
    sliver: SliverLayoutInfoBuilder(
      select: (constraints) => constraints.crossAxisExtent,
      builder: (context, crossAxisExtent) {
        // ~160dp covers: two on phones, more columns rather than giant
        // covers on tablets. Desktop windows take ~200pt covers 20pt apart
        // (209 at a 1400pt window, as the reference app), with two caption
        // lines for the title.
        final spacing = 20.0;
        final columns = (crossAxisExtent / 160).floor().clamp(2, 8);
        final width = (crossAxisExtent - spacing * (columns - 1)) / columns;
        final scaler = MediaQuery.textScalerOf(context);
        // Every phone/tablet tile has the same square cover. Resolve its
        // decode size once here instead of laying out each image to find it.
        final coverExtent = width <= 0
            ? null
            : (width * MediaQuery.devicePixelRatioOf(context)).ceil();
        return SliverGrid.builder(
          gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
            crossAxisCount: columns,
            crossAxisSpacing: spacing,
            mainAxisSpacing: 16,
            mainAxisExtent: width + scaler.scale(16) * 3.2 + 24,
          ),
          itemCount: rows.length,
          itemBuilder: (context, index) {
            final entry = rows[index];
            return DesktopContextMenuRegion(
              touch: true,
              onContextMenu: (position) => _showAlbumMenu(entry, position),
              child: _buildAlbumTile(entry, colors, coverExtent: coverExtent),
            );
          },
        );
      },
    ),
  );

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    // A source chosen here or on another Library page starts the list over.
    ref.listen(librarySourceProvider, (_, _) {
      if (!mounted || !_followsSource) return;
      setState(() => _rows = const []);
      if (_scroll.hasClients) _scroll.jumpTo(0);
    });
    final source = _followsSource || _overview
        ? ref.watch(librarySourceProvider)
        : null;
    final searchingLibrary = _overview && _query.isNotEmpty && !_editShown;
    // What editing hides goes once the rows have settled.
    final restHidden = _editing && _edit.value >= 1;
    Widget rest(Widget sliver) => _phoneOverview
        ? SliverFadeTransition(opacity: _restShown, sliver: sliver)
        : sliver;
    final listInset = wideListInset(context);
    final result = searchingLibrary
        ? const AsyncData(LibraryBrowseState([], hasMore: false))
        : _genres
        ? ref.watch(libraryGenresProvider).whenData(_genreRows)
        : ref.watch(libraryBrowseProvider(_request));
    _loading = result.isLoading || (result.value?.isLoadingMore ?? false);
    _hasMore = result.value?.hasMore ?? false;
    if (result.hasValue) _rows = result.requireValue.entries;
    void reload() => _genres
        ? ref.invalidate(libraryGenresProvider)
        : ref.invalidate(libraryBrowseProvider(_request));
    final periods = _recent ? _addedPeriods(_rows) : const <_AddedPeriod>[];
    // Recently Added's toolbar names the period under it, as the reference's.
    final title =
        widget.artist ??
        (_recent
            ? periods.isEmpty
                  ? context.l10n.libraryRecentlyAdded
                  : periods[_topPeriod.clamp(0, periods.length - 1)].name
            : _overview
            ? context.l10n.navLibrary
            : _artists
            ? context.l10n.searchArtists
            : _genres
            ? context.l10n.libraryGenres
            : context.l10n.searchAlbums);

    final actions = <Widget>[
      if (_overview) const OpenAudioButton(),
      // Desktop has the room for the field itself, ready to type in. It
      // never takes focus on its own: Space must keep playing and pausing.
      // The artist split hands its field to the detail pane's toolbar.
      IconButton(
        tooltip: context.l10n.librarySearchHint,
        icon: const Icon(Icons.search),
        onPressed: _toggleSearch,
      ),
      if (_overview)
        Consumer(
          builder: (context, ref, _) {
            final count = ref.watch(
              downloadQueueLookupProvider.select(
                (s) => s.notCompletedItemIds.length,
              ),
            );
            return TextButton.icon(
              onPressed: () => widget.onOpenSection('downloads'),
              icon: Badge(
                isLabelVisible: count > 0,
                label: Text('$count'),
                child: const Icon(Icons.downloading_outlined),
              ),
              label: Text(context.l10n.libraryDownloads),
            );
          },
        )
      else if (!_artists && !_genres) ...[
        // Recently Added keeps its own order.
        if (!_recent)
          Builder(
            builder: (buttonContext) => IconButton(
              tooltip: context.l10n.searchSortTitle,
              icon: const Icon(Icons.sort),
              onPressed: () => _chooseSort(buttonContext),
            ),
          ),
        Builder(
          builder: (buttonContext) => IconButton(
            tooltip: context.l10n.libraryFilterTitle,
            icon: Badge(
              isLabelVisible: _completeness != null || _source != null,
              child: const Icon(Icons.filter_list),
            ),
            onPressed: () => _followsSource
                ? _chooseFilters(buttonContext)
                : _chooseCompleteness(buttonContext),
          ),
        ),
      ],
    ];
    final searchField = Padding(
      padding: EdgeInsets.fromLTRB(
        mornyePageMargin() + listInset,
        8,
        mornyePageMargin() + listInset,
        16,
      ),
      child: AppSearchField(
        controller: _search,
        autofocus: true,
        hintText: context.l10n.librarySearchHint,
        clearTooltip: context.l10n.dialogClear,
        samplesBackdrop: false,
        onChanged: _searchChanged,
        onClear: () {
          _search.clear();
          _searchChanged('');
        },
      ),
    );
    final scrollView = AppRefreshIndicator(
      onRefresh: () async {
        if (searchingLibrary) return;
        reload();
        await (_genres
            ? ref.read(libraryGenresProvider.future)
            : ref.read(libraryBrowseProvider(_request).future));
      },
      // A click on empty space clears a held cover's ring.
      child: GestureDetector(
        behavior: HitTestBehavior.translucent,
        onTap: _selectedAlbum == null
            ? null
            : () => setState(() => _selectedAlbum = null),
        child: CustomScrollView(
          controller: _scroll,
          physics: const AlwaysScrollableScrollPhysics(),
          slivers: [
            if (_overview)
              AppSliverHeader.tabRoot(
                title: title,
                titleTrailing: MornyeLibraryHeaderControls(
                  swap: _editHeader,
                  editing: _editing,
                  onSearch: () => setState(() => _showSearch = !_showSearch),
                  onEdit: () => _setEditing(true),
                  onDone: () => _setEditing(false),
                ),
                titleTrailingWidth: MornyeLibraryHeaderControls.width,
                alignToContent: true,
              )
            else
              AppSliverHeader.page(title: title, actions: actions),
            AppRefreshIndicator.sliver(enabled: !searchingLibrary && !_editing),
            if (_showSearch)
              SliverToBoxAdapter(
                // Editing folds the field away and keeps what it holds.
                child: _phoneOverview
                    ? SizeTransition(
                        sizeFactor: _restShown,
                        alignment: Alignment.topCenter,
                        child: FadeTransition(
                          opacity: _restShown,
                          child: ExcludeFocus(
                            excluding: _editing,
                            child: searchField,
                          ),
                        ),
                      )
                    : searchField,
              ),
            // Artists has no Filters button to show a chosen source.
            if (_artists && _followsSource)
              SliverToBoxAdapter(
                child: LibrarySourceNote(
                  padding: EdgeInsets.fromLTRB(
                    mornyePageMargin() + listInset,
                    0,
                    mornyePageMargin() + listInset - 8,
                    4,
                  ),
                ),
              ),
            if (searchingLibrary)
              LibrarySearchResults(
                query: _query,
                source: source,
                // A played song continues into the Songs list in its saved
                // sort and the Library's source; the Songs page's other
                // filters last only while it is open.
                songList: (
                  filterMode: 'all',
                  sortMode: ref.watch(
                    settingsProvider.select((s) => s.historySortMode),
                  ),
                  source: source,
                  quality: null,
                  format: null,
                  metadata: null,
                  includeLocal: ref.watch(
                    settingsProvider.select((s) => s.localLibraryEnabled),
                  ),
                ),
                onOpenArtist: _openArtist,
              ),
            if (!searchingLibrary) ...[
              if (_phoneOverview && (_query.isEmpty || _editShown))
                ..._buildSectionSlivers(listInset),
              // The seasonal Rewind, beside the listening history it replays.
              if (_overview &&
                  !restHidden &&
                  _query.isEmpty &&
                  ref.watch(playerUiEnabledProvider) &&
                  ref.watch(
                    settingsProvider.select(
                      (s) => s.listeningStatisticsEnabled,
                    ),
                  ))
                rest(
                  SliverToBoxAdapter(
                    child: ListeningRewindBanner(
                      margin: EdgeInsets.fromLTRB(
                        mornyePageMargin() + listInset,
                        0,
                        mornyePageMargin() + listInset,
                        16,
                      ),
                    ),
                  ),
                ),
              if (_overview && !restHidden)
                rest(
                  SliverToBoxAdapter(
                    child: Padding(
                      padding: EdgeInsets.fromLTRB(
                        mornyePageMargin() + listInset,
                        8,
                        mornyePageMargin() + listInset,
                        16,
                      ),
                      child: Semantics(
                        header: true,
                        child: Text(
                          _query.isEmpty
                              ? context.l10n.libraryRecentlyAdded
                              : context.l10n.searchAlbums,
                          style: Theme.of(context).textTheme.headlineSmall
                              ?.copyWith(fontWeight: FontWeight.bold),
                        ),
                      ),
                    ),
                  ),
                ),
              if (widget.toolbar case final toolbar?)
                SliverToBoxAdapter(child: toolbar)
              else if (widget.artist != null)
                SliverToBoxAdapter(
                  child: Padding(
                    padding: EdgeInsetsDirectional.only(start: 16 + listInset),
                    child: Align(
                      alignment: AlignmentDirectional.centerStart,
                      child: ExpressiveButton(
                        text: true,
                        // A Library artist's page never opens itself.
                        onPressed: () => navigateToArtist(
                          context,
                          artistName: widget.artist!,
                          libraryFallback: false,
                        ),
                        child: Text(context.l10n.libraryArtistPage),
                      ),
                    ),
                  ),
                ),
              if (_rows.isNotEmpty && !restHidden)
                if (_artists || _genres)
                  SliverList.builder(
                    itemCount: _rows.length,
                    itemBuilder: (context, index) {
                      final entry = _rows[index];
                      void open() => _genres
                          ? pushPage<void>(
                              context,
                              (_) => LibraryMixScreen.genre(genre: entry),
                            )
                          : _openArtist(entry.artist);
                      const side = 56.0;
                      final artwork = SizedBox.square(
                        dimension: side,
                        // An artist's own picture, over one of their covers.
                        child: _genres
                            ? LibraryBrowseArtwork(entry: entry)
                            : LibraryArtistPicture(
                                artist: entry.artist,
                                cacheWidth:
                                    (side *
                                            MediaQuery.devicePixelRatioOf(
                                              context,
                                            ))
                                        .ceil(),
                                fallback: (_) =>
                                    LibraryBrowseArtwork(entry: entry),
                              ),
                      );
                      final leading = _genres
                          ? ClipRRect(
                              borderRadius: BorderRadius.circular(8),
                              child: artwork,
                            )
                          : ClipOval(child: artwork);
                      final name = _genres ? entry.name : entry.artist;
                      return Column(
                        children: [
                          DesktopContextMenuRegion(
                            touch: true,
                            onContextMenu: (position) => showContextMenu(
                              context,
                              position: position,
                              groups: [
                                [
                                  ContextMenuAction(
                                    icon: Icons.open_in_new,
                                    label: context.l10n.desktopMenuOpen,
                                    onSelected: open,
                                  ),
                                  homePinMenuAction(
                                    context,
                                    ref,
                                    homePinOfBrowseEntry(
                                      entry,
                                      _genres
                                          ? HomePinKind.genre
                                          : HomePinKind.artist,
                                    ),
                                  ),
                                ],
                                if (!_genres)
                                  artistPictureMenuActions(
                                    context,
                                    ref,
                                    entry.artist,
                                  ),
                              ],
                            ),
                            child: ListTile(
                              contentPadding: EdgeInsets.symmetric(
                                horizontal: mornyePageMargin() + listInset,
                                vertical: 8,
                              ),
                              leading: leading,
                              title: Text(name),
                              subtitle: Text(
                                context.l10n.queueTrackCount(entry.trackCount),
                              ),
                              trailing: const Icon(Icons.chevron_right),
                              onTap: open,
                            ),
                          ),
                          Divider(
                            height: 1,
                            indent: 96 + listInset,
                            endIndent: mornyePageMargin() + listInset,
                          ),
                        ],
                      );
                    },
                  )
                else if (_recent)
                  SliverMainAxisGroup(
                    slivers: [
                      for (final (index, period) in periods.indexed) ...[
                        if (index > 0)
                          SliverToBoxAdapter(
                            child: _buildPeriodHeading(
                              period.name,
                              listInset,
                              _periodKeys[index],
                            ),
                          ),
                        _buildAlbumGrid(
                          period.rows,
                          colors,
                          listInset,
                          top: index == 0 ? 30 : 0,
                        ),
                      ],
                    ],
                  )
                else
                  rest(_buildAlbumGrid(_rows, colors, listInset)),
              if (restHidden)
                const SliverToBoxAdapter()
              else if (result.hasError || result.value?.loadMoreError != null)
                rest(
                  SliverToBoxAdapter(
                    child: Center(
                      child: ExpressiveButton(
                        text: true,
                        onPressed: reload,
                        icon: const AppIcon.adaptive(Icons.refresh),
                        child: Text(context.l10n.dialogRetry),
                      ),
                    ),
                  ),
                )
              else if (_loading)
                rest(
                  const SliverToBoxAdapter(
                    child: Padding(
                      padding: EdgeInsets.all(24),
                      child: Center(child: AppLoadingIndicator()),
                    ),
                  ),
                )
              else if (_rows.isEmpty)
                rest(
                  SliverFillRemaining(
                    hasScrollBody: false,
                    child: _buildEmptyText(context, colors),
                  ),
                ),
            ],
            const NavBarSliverSpacer(),
          ],
        ),
      ),
    );
    if (!_phoneOverview) return scrollView;
    // Back while editing leaves editing, which has already saved.
    return PopScope(
      canPop: !_editing,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop && _editing) _setEditing(false);
      },
      child: scrollView,
    );
  }

  /// Why the page has no rows: a search or filter that matches nothing, an
  /// artist with no albums left, a first scan still running, or an empty
  /// Library.
  Widget _buildEmptyText(BuildContext context, ColorScheme colors) {
    final l10n = context.l10n;
    final filtered =
        _query.isNotEmpty || _completeness != null || _source != null;
    final scanning =
        !filtered &&
        widget.artist == null &&
        ref.watch(localLibraryProvider.select((s) => s.isScanning));
    final title = filtered
        ? l10n.libraryBrowseNoMatches
        : widget.artist != null
        ? l10n.artistShuffleEmpty
        : scanning
        ? l10n.libraryScanning
        : l10n.libraryEmptyCollection;
    return Center(
      child: Padding(
        padding: EdgeInsets.symmetric(
          horizontal: mornyePageMargin() + wideListInset(context),
        ),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(title, textAlign: TextAlign.center),
            if (_query.isNotEmpty)
              Text(
                l10n.searchEmptyResultSubtitle,
                textAlign: TextAlign.center,
                style: TextStyle(color: colors.onSurfaceVariant),
              ),
          ],
        ),
      ),
    );
  }

  Future<void> _playAlbum(LibraryBrowseEntry entry) async {
    try {
      if (entry.source == 'mixed') {
        await playMixedAlbum(ref, entry.key);
      } else if (entry.source == 'local') {
        await playLocalAlbum(ref, await _loadLocalAlbum(entry));
      } else {
        await playDownloadedAlbum(
          ref,
          albumName: entry.name,
          artistName: entry.artist,
        );
      }
    } catch (e) {
      if (mounted) showCannotOpenFileSnackBar(context, e);
    }
  }

  /// The reference app's album menu, with the actions this app has: play
  /// and shuffle, pin and add to a playlist, queue, then share.
  Future<void> _showAlbumMenu(LibraryBrowseEntry entry, Offset position) async {
    var songs = const <LocalLibraryItem>[];
    var items = const <UnifiedLibraryItem>[];
    if (entry.source == 'local') {
      try {
        songs = await _loadLocalAlbum(entry);
        items = [
          for (final song in songs) UnifiedLibraryItem.fromLocalLibrary(song),
        ];
      } catch (_) {}
      if (!mounted) return;
    } else if (entry.source == 'mixed') {
      try {
        items = await ref.read(libraryAlbumSongsProvider(entry.key).future);
      } catch (_) {}
      if (!mounted) return;
    }
    final l10n = context.l10n;
    final root = Navigator.of(context, rootNavigator: true).context;
    final player = ref.read(playerUiEnabledProvider) && items.isNotEmpty;
    Future<void> enqueue({required bool playNext}) =>
        enqueueLibraryItemsWithFeedback(
          root,
          ref.read(musicPlayerControllerProvider),
          items,
          playNext: playNext,
        );
    showContextMenu(
      context,
      position: position,
      groups: [
        [
          ContextMenuAction(
            icon: Icons.open_in_new,
            label: l10n.desktopMenuOpen,
            onSelected: () => _openAlbum(entry),
          ),
          ContextMenuAction(
            icon: Icons.play_arrow,
            label: l10n.tooltipPlay,
            onSelected: () => _playAlbum(entry),
          ),
          if (player)
            ContextMenuAction(
              icon: Icons.shuffle,
              label: l10n.actionShuffle,
              onSelected: () => entry.source == 'mixed'
                  ? playMixedAlbum(ref, entry.key, shuffle: true)
                  : shuffleLocalAlbum(ref, songs),
            ),
        ],
        [
          homePinMenuAction(
            context,
            ref,
            homePinOfBrowseEntry(entry, HomePinKind.album),
          ),
          if (items.isNotEmpty)
            ContextMenuAction(
              icon: Icons.playlist_add,
              label: l10n.collectionAddToPlaylist,
              onSelected: () => showAddTracksToPlaylistSheet(
                root,
                ref,
                [for (final item in items) item.toTrack()],
                playlistNamePrefill: albumPlaylistName(
                  album: entry.name,
                  artist: entry.artist,
                ),
              ),
            ),
        ],
        if (player)
          [
            ContextMenuAction(
              icon: Icons.playlist_play,
              label: l10n.trackPlayNext,
              onSelected: () => enqueue(playNext: true),
            ),
            ContextMenuAction(
              icon: Icons.queue_music,
              label: l10n.trackAddToQueue,
              onSelected: () => enqueue(playNext: false),
            ),
          ],
        [
          ContextMenuAction(
            icon: Icons.ios_share,
            label: l10n.trackMetadataShare,
            onSelected: () => showSongShare(
              root,
              title: entry.name,
              artist: entry.artist,
              album: true,
            ),
          ),
        ],
      ],
    );
  }

  Widget _buildAlbumTile(
    LibraryBrowseEntry entry,
    ColorScheme colors, {
    int? coverExtent,
  }) {
    // On desktop a click opens the album with no ring; a press held past
    // the long-press time rings the cover on release instead.
    Future<void> open() async {
      await _openAlbum(entry);
      if (mounted && _selectedAlbum != null) {
        setState(() => _selectedAlbum = null);
      }
    }

    return MornyeZoomSource(
      radius: 8,
      child: Semantics(
        button: true,
        selected: false,
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: open,
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              AspectRatio(
                aspectRatio: 1,
                child: Stack(
                  fit: StackFit.expand,
                  children: [
                    ClipRRect(
                      borderRadius: BorderRadius.circular(8),
                      child: LibraryBrowseArtwork(
                        entry: entry,
                        localCacheExtent: coverExtent,
                      ),
                    ),
                    if (entry.completeness != null)
                      PositionedDirectional(
                        end: 8,
                        bottom: 8,
                        child: _buildCompletenessBadge(entry.completeness!),
                      ),
                  ],
                ),
              ),
              const SizedBox(height: 8),
              Text(
                entry.name,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: const TextStyle(fontSize: 16),
              ),
              Text(
                entry.artist,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: TextStyle(fontSize: 14, color: colors.onSurfaceVariant),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// A Library album's cover: a scanned album's stored or embedded picture,
/// or a download's stored cover with its embedded one as fallback.
class LibraryBrowseArtwork extends StatefulWidget {
  const LibraryBrowseArtwork({
    super.key,
    required this.entry,
    this.cacheWidth,
    this.localCacheExtent,
  });
  final LibraryBrowseEntry entry;

  /// The known decode width in pixels, or null to let the cover size itself.
  final int? cacheWidth;

  /// The side in pixels of a square local cover crop in the phone grid.
  final int? localCacheExtent;

  @override
  State<LibraryBrowseArtwork> createState() => _LibraryBrowseArtworkState();
}

class _LibraryBrowseArtworkState extends State<LibraryBrowseArtwork> {
  @override
  void initState() {
    super.initState();
    DownloadedEmbeddedCoverResolver.previewsCleared.addListener(_resolveAgain);
  }

  @override
  void dispose() {
    DownloadedEmbeddedCoverResolver.previewsCleared.removeListener(
      _resolveAgain,
    );
    super.dispose();
  }

  void _resolveAgain() {
    if (mounted) setState(() {});
  }

  @override
  Widget build(BuildContext context) {
    final entry = widget.entry;
    final localCacheWidth = widget.localCacheExtent ?? widget.cacheWidth;
    Widget fallback(BuildContext context) => ColoredBox(
      color: Theme.of(context).colorScheme.surfaceContainerHighest,
      child: Center(
        child: Icon(
          Icons.album_outlined,
          size: 40,
          color: Theme.of(context).colorScheme.onSurfaceVariant,
        ),
      ),
    );
    if (entry.source == 'local') {
      return LocalLibraryArtworkBuilder(
        coverPath: entry.cover,
        filePath: entry.samplePath,
        builder: (context, cover) => cover == null
            ? fallback(context)
            : LocalOrNetworkCoverImage(
                url: cover,
                placeholder: fallback,
                localCacheWidth: localCacheWidth,
                localCacheHeight: widget.localCacheExtent,
                networkCacheWidth: widget.cacheWidth,
              ),
      );
    }
    final stored = entry.cover?.isNotEmpty == true;
    final embedded = stored
        ? null
        : DownloadedEmbeddedCoverResolver.resolve(
            entry.samplePath,
            onChanged: _resolveAgain,
          );
    final cover = stored ? entry.cover! : embedded;
    return cover == null
        ? fallback(context)
        : LocalOrNetworkCoverImage(
            url: cover,
            placeholder: fallback,
            songFile: stored ? entry.samplePath : null,
            localCacheWidth: localCacheWidth,
            localCacheHeight: widget.localCacheExtent,
            networkCacheWidth: widget.cacheWidth,
          );
  }
}
