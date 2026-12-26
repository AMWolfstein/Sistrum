import 'package:audio_service/audio_service.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:mornye/models/settings.dart';
import 'package:mornye/services/ffaudio_playback_deck.dart';
import 'package:mornye/services/music_player_service.dart';

import 'support/ffaudio_engine_fake.dart';
import 'support/music_player_automix_harness.dart';

const _tracks = testTracks;
const _until = waitUntil;

Iterable<String> get _gaplessDecks =>
    native.live.where((id) => id.startsWith('music-gapless-'));

/// Puts a player on the FFaudio decks in place of the harness's: the engine
/// takes the next song into its own queue.
Future<void> _playOnTheEngine() async {
  await handler.dispose();
  engine = FFaudioEngineFake()..duration = const Duration(minutes: 1);
  FFaudioPlaybackDeck.debugEngine = engine;
  addTearDown(() => FFaudioPlaybackDeck.debugEngine = null);
  PlaybackDependencies.debugDeck = null;
  handler = MusicPlayerHandler(
    autoMixAnalyzer: analyzer,
    autoMixEffectRenderer: effectRenderer,
    autoplayLibraryLoader: autoplayLoader,
    hapticsAnalyzer: hapticsAnalyzer,
    hapticPulse: (_, _) async {},
  );
}

/// Plays [_tracks] from 45 of 60 seconds, inside the preparation lead.
Future<void> _playNearTheEnd() async {
  await handler.setQueueAndPlay(_tracks);
  await _until(() => handler.mediaItem.value?.duration != null);
  await handler.seek(const Duration(seconds: 45));
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  setUp(() => SharedPreferences.setMockInitialValues({}));
  setUpMusicPlayerHarness();

  test('Gapless playback is on by default and persists when turned off', () {
    expect(const AppSettings().gaplessPlayback, isTrue);
    expect(AppSettings.fromJson({}).gaplessPlayback, isTrue);
    final off = const AppSettings().copyWith(gaplessPlayback: false);
    expect(AppSettings.fromJson(off.toJson()).gaplessPlayback, isFalse);
  });

  test('the next song loads before the end and starts on completion', () async {
    setGaplessEnabled(true);
    await _playNearTheEnd();
    await _until(() => _gaplessDecks.length == 1);
    final next = _gaplessDecks.single;
    await _until(() => native.sources[next] == '/two.flac');
    expect(native.playing, {'music-player'});

    await native.complete('music-player');
    await _until(() => handler.mediaItem.value?.id == 'two');
    expect(native.playing, {next});
    expect(native.live, {next});
    // The prepared deck played; nothing loaded the song again.
    expect(native.calls.where((call) => call.$2 == 'setSourceUrl').length, 2);
    expect(handler.playbackState.value.playing, isTrue);
    expect(handler.queue.value.map((item) => item.id), ['one', 'two', 'three']);
  });

  test('repeat all joins the last song to the first', () async {
    setGaplessEnabled(true);
    await handler.setRepeatMode(AudioServiceRepeatMode.all);
    await handler.setQueueAndPlay(_tracks, initialIndex: 2);
    await _until(() => handler.mediaItem.value?.duration != null);
    await handler.seek(const Duration(seconds: 45));
    await _until(() => _gaplessDecks.length == 1);
    final next = _gaplessDecks.single;
    await _until(() => native.sources[next] == '/one.flac');

    await native.complete('music-player');
    await _until(() => handler.mediaItem.value?.id == 'one');
    expect(native.playing, {next});
  });

  test('a queue change drops the prepared song and its link', () async {
    await _playOnTheEngine();
    setGaplessEnabled(true);
    await _playNearTheEnd();
    await _until(() => engine.queued != 0);

    await handler.setRepeatMode(AudioServiceRepeatMode.one);
    await _until(() => engine.queued == 0);

    // Repeat one keeps the ordinary transition.
    engine.end(engine.current);
    await _until(() => engine.count('play') == 2);
    expect(handler.mediaItem.value?.id, 'one');
    expect(engine.sources[engine.heard], '/one.flac');
    await Future<void>.delayed(const Duration(milliseconds: 600));
    expect(engine.queued, 0);
  });

  test('turning gapless off drops the prepared song', () async {
    setGaplessEnabled(true);
    await _playNearTheEnd();
    await _until(() => _gaplessDecks.length == 1);

    setGaplessEnabled(false);
    await _until(() => _gaplessDecks.isEmpty);
    await native.complete('music-player');
    await _until(() => handler.mediaItem.value?.id == 'two');
    expect(native.sources['music-player'], '/two.flac');
  });

  test('AutoMix replaces gapless playback', () async {
    setGaplessEnabled(true);
    setAutoMixEnabled(true);
    await _playNearTheEnd();
    await Future<void>.delayed(const Duration(milliseconds: 600));
    expect(_gaplessDecks, isEmpty);
  });

  group('albums played straight through with AutoMix on', () {
    PlayableMedia albumSong(String id, int track) => PlayableMedia(
      id: id,
      source: '/$id.flac',
      title: id,
      artist: 'Artist',
      album: 'Album',
      trackNumber: track,
    );

    String? queued() => engine.sources[engine.queued];

    /// AutoMix mixes on the engine only, so these songs play on it.
    Future<void> playNearTheEnd(List<PlayableMedia> songs) async {
      await handler.setQueueAndPlay(songs);
      await _until(() => handler.mediaItem.value?.duration != null);
      await handler.seek(const Duration(seconds: 45));
      await _until(() => engine.queued != 0);
    }

    setUp(() async {
      await _playOnTheEngine();
      setGaplessEnabled(true);
      setAutoMixEnabled(true);
    });

    test('the next track of the album plays gapless, unmixed', () async {
      await playNearTheEnd([albumSong('a1', 1), albumSong('a2', 2)]);
      expect(queued(), '/a2.flac');
      expect(engine.mix, isNull);
      expect(analyzer.calls, isEmpty);

      engine.startQueued();
      await _until(() => handler.mediaItem.value?.id == 'a2');
      expect(engine.count('play'), 1);
      expect(analyzer.calls, isEmpty);
    });

    test('a song out of album order is left to AutoMix', () async {
      await playNearTheEnd([albumSong('a1', 1), albumSong('a3', 3)]);
      expect(analyzer.calls, hasLength(2));
      expect(engine.mix!.fade, greaterThan(Duration.zero));
    });

    test('turned off, AutoMix mixes the album as before', () async {
      setAutoMixAlbumsStraight(false);
      await playNearTheEnd([albumSong('a1', 1), albumSong('a2', 2)]);
      expect(analyzer.calls, hasLength(2));
      expect(engine.mix!.fade, greaterThan(Duration.zero));
    });

    test('turning it on drops a prepared mix for gapless playback', () async {
      setAutoMixAlbumsStraight(false);
      await playNearTheEnd([albumSong('a1', 1), albumSong('a2', 2)]);
      final mix = engine.queued;
      setAutoMixAlbumsStraight(true);
      await _until(() => engine.queued != mix && engine.queued != 0);
      expect(queued(), '/a2.flac');
      // The playing song plays to its own end, as a join does.
      expect(engine.trackEnds[engine.current] ?? Duration.zero, Duration.zero);
      expect(handler.mediaItem.value?.id, 'a1');
    });

    test('the boundary after the album mixes again', () async {
      await playNearTheEnd([
        albumSong('a1', 1),
        albumSong('a2', 2),
        const PlayableMedia(
          id: 'other',
          source: '/other.flac',
          title: 'Other',
          artist: 'Someone',
          album: 'Another',
          trackNumber: 3,
        ),
      ]);
      engine.open(engine.queued);
      engine.startQueued();
      await _until(() => handler.mediaItem.value?.id == 'a2');
      await _until(() => queued() == '/other.flac');
      expect(analyzer.calls, ['/a2.flac', '/other.flac']);
      expect(engine.mix!.fade, greaterThan(Duration.zero));
    });
  });

  test('a song far from its end does not load the next one', () async {
    setGaplessEnabled(true);
    await handler.setQueueAndPlay(_tracks);
    await Future<void>.delayed(const Duration(milliseconds: 600));
    expect(_gaplessDecks, isEmpty);
  });

  fakeTimeTest('every tick close to the lead reads the position', () async {
    setGaplessEnabled(true);
    await handler.setQueueAndPlay(_tracks);
    await _until(() => handler.mediaItem.value?.duration != null);
    native.clocks['music-player'] = time.stopwatch()..start();
    await handler.seek(const Duration(seconds: 29));
    await Future<void>.delayed(const Duration(milliseconds: 100));
    int reads() => native.calls
        .where(
          (call) =>
              call.$1 == 'music-player' && call.$2 == 'getCurrentPosition',
        )
        .length;
    final before = reads();
    await Future<void>.delayed(const Duration(milliseconds: 600));
    expect(reads() - before, 3);
    expect(_gaplessDecks, isEmpty);
    await _until(() => _gaplessDecks.length == 1);
  });
}
