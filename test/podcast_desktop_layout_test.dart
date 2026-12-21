import 'package:audio_service/audio_service.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_riverpod/misc.dart' show Override;
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:mornye/l10n/l10n.dart';
import 'package:mornye/models/settings.dart';
import 'package:mornye/providers/music_player_provider.dart';
import 'package:mornye/providers/podcast_provider.dart';
import 'package:mornye/providers/settings_provider.dart';
import 'package:mornye/screens/podcasts/podcast_downloads_screen.dart';
import 'package:mornye/screens/podcasts/podcast_show_screen.dart';
import 'package:mornye/services/media_chapters.dart';
import 'package:mornye/services/media_kind.dart';
import 'package:mornye/services/media_progress.dart';
import 'package:mornye/theme/app_theme.dart';
import 'package:mornye/theme/mornye_theme.dart';
import 'package:mornye/widgets/podcasts/podcast_episode_details.dart';
import 'package:mornye/widgets/track_card.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'support/fixed_settings.dart';

const _feedUrl = 'https://example.com/feeds/show.xml';

final _show = PodcastShow(
  id: podcastShowId(_feedUrl),
  feedUrl: _feedUrl,
  title: 'Show 1',
  author: 'Host 1',
  subscribedAt: DateTime(2026),
);

PodcastEpisode _episode(int n) => PodcastEpisode(
  id: podcastEpisodeId(_show.id, 'guid-$n'),
  showId: _show.id,
  guid: 'guid-$n',
  title: 'Episode $n',
  audioUrl: 'https://example.com/audio/$n.mp3',
  published: DateTime.utc(2026, 1, n),
  duration: const Duration(minutes: 30),
  sizeBytes: 2 * 1024 * 1024,
);

PodcastEpisodeView _view(int n, {bool isNew = false, Duration? position}) {
  final episode = _episode(n);
  return PodcastEpisodeView(
    episode: episode,
    show: _show,
    isNew: isNew,
    progress: position == null
        ? null
        : MediaProgress(
            mediaId: episode.id,
            kind: MediaKind.episode,
            collectionId: _show.id,
            position: position,
            duration: const Duration(minutes: 30),
            finished: false,
            updatedAt: DateTime(2026, 2),
          ),
  );
}

class _Podcasts extends PodcastsNotifier {
  @override
  PodcastsState build() => PodcastsState(
    isLoaded: true,
    shows: [PodcastShowSummary(show: _show, episodes: 3)],
  );

  @override
  Future<void> markShowSeen(String showId) async {}
}

class _Actions extends PodcastActions {
  _Actions(super.ref);

  final downloads = <String>[];

  @override
  Future<void> download(PodcastEpisode episode) async =>
      downloads.add(episode.id);
}

final _views = [
  _view(3, isNew: true),
  _view(2, position: const Duration(minutes: 10)),
  _view(1),
];

List<Override> _overrides({List<PodcastDownloadEntry> entries = const []}) => [
  settingsProvider.overrideWith(
    () => FixedSettingsNotifier(const AppSettings(localLibraryEnabled: false)),
  ),
  playerUiEnabledProvider.overrideWithValue(true),
  currentMediaItemProvider.overrideWithBuild(
    (ref, notifier) => Stream<MediaItem?>.value(null),
  ),
  playbackStateProvider.overrideWith((_) => Stream.value(PlaybackState())),
  podcastsProvider.overrideWith(_Podcasts.new),
  podcastEpisodesProvider.overrideWith((ref, showId) async => _views),
  podcastEpisodeListProvider.overrideWith((ref, query) async => _views),
  podcastDownloadStateProvider.overrideWith(
    (ref, id) => PodcastDownloadState.none,
  ),
  podcastActionsProvider.overrideWith((ref) => _Actions(ref)),
  podcastDownloadEntriesProvider.overrideWith((ref) async => entries),
  podcastDownloadsSizeProvider.overrideWith((ref) async => 0),
  podcastChartProvider.overrideWith(
    (ref, genre) async => const [
      PodcastSearchResult(
        title: 'Popular 1',
        author: 'Host',
        feedUrl: 'https://example.com/feeds/p1.xml',
      ),
    ],
  ),
  podcastEpisodeChaptersProvider.overrideWith(
    (ref, episode) async => const [
      MediaChapter(title: 'Opening', start: Duration.zero),
    ],
  ),
];

Future<void> _pump(
  WidgetTester tester,
  Widget home, {
  bool mornye = true,
  List<PodcastDownloadEntry> entries = const [],
}) async {
  SharedPreferences.setMockInitialValues({});
  tester.view.physicalSize = const Size(1200, 900);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);
  await tester.pumpWidget(
    ProviderScope(
      overrides: _overrides(entries: entries),
      child: MaterialApp(
        theme: mornye ? MornyeTheme.build(Brightness.dark) : AppTheme.light(),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: home,
      ),
    ),
  );
  for (var i = 0; i < 10; i++) {
    await tester.pump(const Duration(milliseconds: 100));
  }
}

void main() {
  testWidgets('a phone keeps its cards', (tester) async {
    await _pump(tester, const PodcastShowScreen(feedUrl: _feedUrl));
    expect(find.byType(TrackCard), findsNWidgets(3));
  });
}
