import 'dart:async';

import 'package:audio_service/audio_service.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/services/music_player_service.dart';
import 'package:mornye/models/settings.dart';
import 'package:mornye/services/playback_notification.dart';
import 'package:mornye/services/playback_deck.dart';

import 'support/music_player_automix_harness.dart';

const _tracks = testTracks;
const _until = waitUntil;

/// Enough songs that a reshuffled pass repeats the previous order only about
/// once in 360,000 draws.
final _passTracks = [
  for (var i = 0; i < 10; i++)
    PlayableMedia(
      id: 'song-$i',
      source: '/song-$i.flac',
      title: 'Song $i',
      artist: 'Artist',
    ),
];

// The mixing itself, on the plan the player gives the engine, is in
// ffaudio_transitions_test.dart.

String? get _source => engine.sources[engine.heard];
String? get _prepared => engine.opened[engine.heard];
List<String> get _resumed => engine.resumed;
double? get _speed => engine.speed;
bool get _audible => engine.current != 0 && !engine.paused;
bool get _silent => engine.current == 0 || engine.paused;
bool get _opening => engine.count('play') > 0;

Completer<void> _hold(String source) => engine.held[source] = Completer<void>();

/// What the file behind the descriptor [source] now holds. The engine opens a
/// descriptor by its number, as `fdsource:`.
void _setContents(String source, String contents) =>
    engine.contents['fdsource:${source.split('/').last}'] = contents;

Future<void> _complete() async => engine.end(engine.current);

void main() {
  setUpMusicPlayerHarness(ffaudio: true);

  test('DSP preferences persist', () {
    final selected = const AppSettings().copyWith(
      autoMix: true,
      playbackNormalization: true,
    );
    final restored = AppSettings.fromJson(selected.toJson());
    expect(restored.autoMix, isTrue);
    expect(restored.playbackNormalization, isTrue);
  });

  test(
    'Autoplay waits for a search queue before choosing suggestions',
    () async {
      var reads = 0;
      autoplayLoader = (_) async {
        reads++;
        return _tracks;
      };
      setAutoplayEnabled(true);
      final ready = Completer<void>();
      await handler.playWithQueue(_tracks.first, (_) async {
        await ready.future;
        return (items: [_tracks.first, _tracks[1]], index: 0);
      });
      await pumpEventQueue();
      expect(reads, 0);
      ready.complete();
      await _until(() => handler.queue.value.length == 3);
      expect(reads, 1);
      expect(handler.queue.value.map((item) => item.id), [
        'one',
        'two',
        'three',
      ]);
      expect(handler.queue.value[1].extras?['autoplay'], isNull);
      expect(handler.queue.value.last.extras?['autoplay'], true);
    },
  );

  test(
    'Autoplay fills a single-track queue and follows its visible order',
    () async {
      setAutoplayEnabled(true);
      await handler.setQueueAndPlay([_tracks.first]);
      await _until(() => handler.queue.value.length == 3);
      final planned = handler.queue.value.toList();
      expect(planned.first.id, 'one');
      expect(
        planned.skip(1).every((item) => item.extras?['autoplay'] == true),
        isTrue,
      );
      await _complete();
      await _until(() => handler.mediaItem.value?.id == planned[1].id);
      expect(_source, planned[1].extras?['source']);
      setAutoplayEnabled(false);
      expect(handler.queue.value.map((item) => item.id), [
        'one',
        planned[1].id,
      ]);
      expect(handler.playbackState.value.playing, isTrue);
    },
  );

  test(
    'manual additions precede Autoplay and survive disabling or repeat',
    () async {
      setAutoplayEnabled(true);
      await handler.setQueueAndPlay([_tracks.first]);
      await _until(() => handler.queue.value.length == 3);
      const manual = PlayableMedia(
        id: 'manual',
        source: '/manual.flac',
        title: 'Manual',
        artist: 'Other',
      );
      await handler.enqueue(manual);
      expect(handler.queue.value[1].id, 'manual');
      musicPlayerRuntime.configure(
        musicPlayerRuntime.settings.copyWith(autoplayRandomness: 0.75),
      );
      await _until(() => handler.queue.value.length == 4);
      expect(handler.queue.value.take(2).map((item) => item.id), [
        'one',
        'manual',
      ]);
      expect(handler.mediaItem.value?.id, 'one');
      expect(handler.playbackState.value.playing, isTrue);
      await handler.setShuffleMode(AudioServiceShuffleMode.all);
      expect(handler.queue.value[1].id, 'manual');
      await handler.setShuffleMode(AudioServiceShuffleMode.none);
      expect(handler.queue.value[1].id, 'manual');
      await handler.setRepeatMode(AudioServiceRepeatMode.all);
      expect(handler.queue.value.map((item) => item.id), ['one', 'manual']);
      await handler.setRepeatMode(AudioServiceRepeatMode.none);
      await _until(() => handler.queue.value.length == 4);
      setAutoplayEnabled(false);
      expect(handler.queue.value.map((item) => item.id), ['one', 'manual']);
    },
  );

  for (final refresh in [
    'new search',
    'new search after shuffle',
    'toggle',
    'randomness',
  ]) {
    test('Autoplay rotates recent suggestions after $refresh', () async {
      final candidates = [
        for (var i = 0; i < 12; i++)
          PlayableMedia(
            id: 'suggestion-$i',
            source: '/suggestion-$i.flac',
            title: 'Suggestion $i',
            artist: 'Artist $i',
            genre: i < 6 ? 'Pop; Dance' : 'Rock',
          ),
      ];
      autoplayLoader = (_) async => candidates;
      setAutoplayEnabled(true);
      await handler.setQueueAndPlay([
        const PlayableMedia(
          id: 'search-pop',
          source: '/search-pop.flac',
          title: 'Search Pop',
          artist: 'Seed',
          genre: 'Pop',
        ),
      ]);
      await _until(() => handler.queue.value.length == 7);
      final first = handler.queue.value.skip(1).map((item) => item.id).toSet();
      expect(first, candidates.take(6).map((item) => item.id).toSet());

      if (refresh == 'new search after shuffle') {
        await handler.setShuffleMode(AudioServiceShuffleMode.all);
      }
      if (refresh == 'toggle') {
        setAutoplayEnabled(false);
        setAutoplayEnabled(true);
      } else if (refresh == 'randomness') {
        musicPlayerRuntime.configure(
          musicPlayerRuntime.settings.copyWith(autoplayRandomness: 1),
        );
      } else {
        await handler.setQueueAndPlay([
          const PlayableMedia(
            id: 'search-dance',
            source: '/search-dance.flac',
            title: 'Search Dance',
            artist: 'Another seed',
            genre: 'Dance',
          ),
        ]);
      }
      await _until(() => handler.queue.value.length == 7);
      final next = handler.queue.value.skip(1).map((item) => item.id).toSet();
      expect(next.intersection(first), isEmpty);
      expect(next, candidates.skip(6).map((item) => item.id).toSet());
    });
  }

  test(
    'pending Autoplay is discarded after disabling or replacing the queue',
    () async {
      final pending = Completer<List<PlayableMedia>>();
      autoplayLoader = (_) => pending.future;
      setAutoplayEnabled(true);
      await handler.setQueueAndPlay([_tracks.first]);
      setAutoplayEnabled(false);
      await handler.setQueueAndPlay([_tracks.last]);
      pending.complete(_tracks);
      await Future<void>.delayed(const Duration(milliseconds: 50));
      expect(handler.queue.value.map((item) => item.id), ['three']);
      expect(_source, '/three.flac');
    },
  );

  test('Autoplay looks up songs for the last manually queued track', () async {
    PlayableMedia song(String id, String genre) => PlayableMedia(
      id: id,
      source: '/$id.flac',
      title: id,
      artist: id,
      genre: genre,
    );
    final rock = song('rock', 'Rock'), jazz = song('jazz', 'Jazz');
    final seeds = <String>[];
    autoplayLoader = (seed) async {
      seeds.add(seed.id);
      return [song('more rock', 'Rock'), song('more jazz', 'Jazz')];
    };
    await handler.setQueueAndPlay([rock, jazz]);
    setAutoplayEnabled(true);
    await _until(() => handler.queue.value.length == 4);
    expect(seeds, ['jazz']);
    expect(handler.queue.value.map((item) => item.id), [
      'rock',
      'jazz',
      'more jazz',
      'more rock',
    ]);
  });

  test('Autoplay remembers a manual play from a replaced queue', () async {
    final played = _tracks.first;
    await handler.setQueueAndPlay([played]);
    final fresh = [
      for (var i = 0; i < 6; i++)
        PlayableMedia(
          id: 'fresh-$i',
          source: '/fresh-$i.flac',
          title: 'Fresh $i',
          artist: played.artist,
        ),
    ];
    autoplayLoader = (_) async => [played, ...fresh];
    await handler.setQueueAndPlay([_tracks.last]);
    setAutoplayEnabled(true);
    await _until(() => handler.queue.value.length == 7);
    expect(
      handler.queue.value.skip(1).map((item) => item.id).toSet(),
      fresh.map((item) => item.id).toSet(),
    );
  });

  test('pause during an Autoplay refill prevents automatic resume', () async {
    final pending = Completer<List<PlayableMedia>>();
    autoplayLoader = (_) => pending.future;
    setAutoplayEnabled(true);
    await handler.setQueueAndPlay([_tracks.first]);
    await _complete();
    await handler.pause();
    pending.complete(_tracks);
    await Future<void>.delayed(const Duration(milliseconds: 50));
    expect(handler.mediaItem.value?.id, 'one');
    expect(handler.playbackState.value.playing, isFalse);
    expect(_resumed, ['/one.flac']);
  });

  test(
    'replacing a queue invalidates an in-flight recommendation batch',
    () async {
      final pending = Completer<List<PlayableMedia>>();
      autoplayLoader = (seed) =>
          seed.id == 'one' ? pending.future : Future.value([]);
      setAutoplayEnabled(true);
      await handler.setQueueAndPlay([_tracks.first]);
      await handler.setQueueAndPlay([_tracks.last]);
      pending.complete(_tracks);
      await Future<void>.delayed(const Duration(milliseconds: 50));
      expect(handler.queue.value.map((item) => item.id), ['three']);
      expect(_source, '/three.flac');
    },
  );

  test(
    'duplicate completion while recommendations load advances only once',
    () async {
      final pending = Completer<List<PlayableMedia>>();
      autoplayLoader = (_) => pending.future;
      setAutoplayEnabled(true);
      await handler.setQueueAndPlay([_tracks.first]);
      await _complete();
      await _complete();
      pending.complete(_tracks);
      await _until(() => handler.playbackState.value.queueIndex == 1);
      await Future<void>.delayed(const Duration(milliseconds: 50));
      expect(handler.playbackState.value.queueIndex, 1);
      expect(handler.mediaItem.value?.id, handler.queue.value[1].id);
    },
  );

  test(
    'Autoplay never adds a song dismissed from the current queue again',
    () async {
      setAutoplayEnabled(true);
      await handler.setQueueAndPlay([_tracks.first]);
      await _until(() => handler.queue.value.length == 3);
      final removed = handler.queue.value[1];
      handler.removeQueuedItem(removed);
      await handler.skipToNext();
      await Future<void>.delayed(const Duration(milliseconds: 50));
      expect(handler.queue.value.any((item) => item.id == removed.id), isFalse);
    },
  );

  test('empty Library ends playback and does not repeatedly refill', () async {
    var loads = 0;
    autoplayLoader = (_) async {
      loads++;
      return [];
    };
    setAutoplayEnabled(true);
    await handler.setQueueAndPlay([_tracks.first]);
    await _complete();
    await _until(
      () =>
          handler.playbackState.value.processingState ==
          AudioProcessingState.completed,
    );
    expect(handler.queue.value, hasLength(1));
    expect(loads, 1);
  });

  test(
    'rapid Next keeps the final audible source and displayed title together',
    () async {
      final gate = _hold('/one.flac');
      final first = handler.setQueueAndPlay(_tracks);
      await _until(() => _opening);
      final second = handler.skipToNext();
      final third = handler.skipToNext();
      await Future<void>.delayed(const Duration(milliseconds: 30));
      gate.complete();
      await Future.wait([first, second, third]);
      expect(handler.mediaItem.value?.id, 'three');
      expect(_source, '/three.flac');
      expect(_resumed, ['/three.flac']);
    },
  );

  for (final shuffle in [false, true]) {
    test('Previous changes both title and audio (shuffle: $shuffle)', () async {
      if (shuffle) await handler.setShuffleMode(AudioServiceShuffleMode.all);
      await handler.setQueueAndPlay(_tracks);
      final ordered = handler.queue.value.map((item) => item.id).toList();
      await handler.skipToNext();
      await handler.skipToNext();
      expect(_source, '/${ordered[2]}.flac');

      // Repeat-one affects automatic completion, not an explicit Previous.
      await handler.setRepeatMode(AudioServiceRepeatMode.one);
      for (final id in ordered.take(2).toList().reversed) {
        await handler.skipToPrevious();
        expect(handler.mediaItem.value?.id, id);
        expect(_prepared, '/$id.flac');
        expect(_resumed.last, '/$id.flac');
        expect(_audible, isTrue);
      }
    });
  }

  test('rapid Previous discards a later track still preparing', () async {
    final gate = _hold('/three.flac');
    final last = handler.setQueueAndPlay(_tracks, initialIndex: 2);
    await _until(() => _opening);
    final second = handler.skipToPrevious();
    final first = handler.skipToPrevious();
    await Future<void>.delayed(const Duration(milliseconds: 30));
    gate.complete();
    await Future.wait([last, second, first]);
    expect(handler.mediaItem.value?.id, 'one');
    expect(_prepared, '/one.flac');
    expect(_resumed, ['/one.flac']);
  });

  test('Next and Previous reload a recycled SAF descriptor', () async {
    const descriptor = '/proc/self/fd/42';
    _setContents(descriptor, 'first file');
    await handler.setQueueAndPlay([
      const PlayableMedia(
        id: 'first',
        source: descriptor,
        title: 'First',
        artist: 'Artist',
      ),
      const PlayableMedia(
        id: 'second',
        source: descriptor,
        title: 'Second',
        artist: 'Artist',
      ),
    ]);
    expect(_prepared, 'first file');
    _setContents(descriptor, 'second file');
    await handler.skipToNext();
    expect(handler.mediaItem.value?.title, 'Second');
    expect(_prepared, 'second file');
    expect(_audible, isTrue);

    _setContents(descriptor, 'first file');
    await handler.skipToPrevious();
    expect(handler.mediaItem.value?.title, 'First');
    expect(_prepared, 'first file');
    expect(_audible, isTrue);
  });

  test('replacing a queue during preparation drops the old request', () async {
    final gate = _hold('/one.flac');
    final first = handler.setQueueAndPlay(_tracks);
    await _until(() => _opening);
    final replacement = handler.setQueueAndPlay([_tracks[1]]);
    gate.complete();
    await Future.wait([first, replacement]);
    expect(handler.mediaItem.value?.id, 'two');
    expect(_source, '/two.flac');
    expect(_resumed, ['/two.flac']);
  });

  test('a song still preparing does not hold up the next one', () async {
    // A server that never answers keeps the first song preparing.
    final gate = _hold('/one.flac');
    final first = handler.setQueueAndPlay(_tracks);
    await _until(() => _opening);
    await handler.skipToNext();
    await first;
    expect(handler.mediaItem.value?.id, 'two');
    expect(_source, '/two.flac');
    expect(_resumed, ['/two.flac']);
    gate.complete();
  });

  for (final stop in [false, true]) {
    test(
      'a pending prepare cannot resume after ${stop ? 'stop' : 'pause'}',
      () async {
        final gate = _hold('/one.flac');
        final first = handler.setQueueAndPlay(_tracks);
        await _until(() => _opening);
        final cancel = stop ? handler.stop() : handler.pause();
        gate.complete();
        await Future.wait([first, cancel]);
        expect(_resumed, isEmpty);
        expect(_silent, isTrue);
        expect(handler.playbackState.value.playing, isFalse);
        if (stop) expect(handler.mediaItem.value, isNull);
      },
    );
  }

  for (final action in ['pause', 'stop', 'dispose']) {
    test('$action cancels a source that never finishes preparing', () async {
      final gate = _hold('/one.flac');
      final first = handler.setQueueAndPlay(_tracks);
      await _until(() => _opening);
      final cancel = switch (action) {
        'pause' => handler.pause(),
        'stop' => handler.stop(),
        _ => handler.dispose(),
      };
      try {
        await cancel.timeout(const Duration(seconds: 1));
        await first;
        expect(_resumed, isEmpty);
        expect(_silent, isTrue);
      } finally {
        gate.complete();
        await Future.wait([first, cancel]);
      }
    });
  }

  test('notification actions survive theme changes', () async {
    await handler.restoreSession(
      items: _tracks,
      index: 0,
      position: const Duration(seconds: 12),
      shuffle: false,
    );
    configurePlaybackNotification(
      presentation: const PlaybackNotification(
        mornye: true,
        mediaId: 'one',
        source: '/one.flac',
        loved: true,
      ),
      toggleFavorite: (_) async => false,
    );
    final state = handler.playbackState.value;
    expect(state.playing, isFalse);
    expect(state.updatePosition, const Duration(seconds: 12));
    expect(state.controls.map((control) => control.action), [
      MediaAction.custom,
      MediaAction.skipToPrevious,
      MediaAction.play,
      MediaAction.skipToNext,
      MediaAction.custom,
    ]);
    expect(state.controls.first.androidIcon, contains('star_filled'));
    expect(
      state.controls.last.customAction?.name,
      PlaybackNotification.shuffleAction,
    );
    expect(state.androidCompactActionIndices, [1, 2, 3]);
    expect(state.controls[1].androidIcon, 'drawable/ic_widget_previous');
    expect(state.controls[2].androidIcon, 'drawable/ic_widget_play');
    expect(state.controls[3].androidIcon, 'drawable/ic_widget_next');

    configurePlaybackNotification(
      presentation: const PlaybackNotification(
        mediaId: 'one',
        source: '/one.flac',
        loved: true,
      ),
      toggleFavorite: (_) async => false,
    );
    final material = handler.playbackState.value;
    expect(
      material.controls.first.customAction?.name,
      PlaybackNotification.favoriteAction,
    );
    expect(material.controls.first.androidIcon, contains('star_filled'));
    expect(material.controls.sublist(1, 4), [
      MediaControl.skipToPrevious,
      MediaControl.play,
      MediaControl.skipToNext,
    ]);
    expect(
      material.controls.last.customAction?.name,
      PlaybackNotification.shuffleAction,
    );
    expect(material.androidCompactActionIndices, [1, 2, 3]);
    expect(material.updatePosition, state.updatePosition);
    handler.playbackState.add(
      PlaybackState(
        playing: true,
        processingState: AudioProcessingState.ready,
        updatePosition: const Duration(seconds: 12),
        updateTime: DateTime.now().subtract(const Duration(seconds: 5)),
      ),
    );
    configurePlaybackNotification(
      presentation: const PlaybackNotification(mornye: true),
      toggleFavorite: (_) async => false,
    );
    expect(
      handler.playbackState.value.updatePosition.inMilliseconds,
      inInclusiveRange(17000, 17200),
      reason: 'Changing icons must not reset the live playback position',
    );
  });

  test(
    'Material notification shuffle toggles queue order without restarting audio',
    () async {
      configurePlaybackNotification(
        presentation: const PlaybackNotification(),
        toggleFavorite: (_) async => false,
      );
      await handler.setQueueAndPlay(_tracks, initialIndex: 1);
      final resumed = List.of(_resumed);

      await handler.customAction(PlaybackNotification.shuffleAction);
      expect(
        handler.playbackState.value.shuffleMode,
        AudioServiceShuffleMode.all,
      );
      expect(handler.queue.value.first.id, 'two');
      expect(handler.queue.value.map((item) => item.id).toSet(), {
        'one',
        'two',
        'three',
      });
      expect(handler.mediaItem.value?.id, 'two');
      expect(
        handler.playbackState.value.controls.last.androidIcon,
        endsWith('shuffle_on'),
      );
      expect(handler.playbackState.value.controls.last.label, 'Shuffle on');

      await handler.customAction(PlaybackNotification.shuffleAction);
      expect(
        handler.playbackState.value.shuffleMode,
        AudioServiceShuffleMode.none,
      );
      expect(handler.queue.value.map((item) => item.id), [
        'one',
        'two',
        'three',
      ]);
      expect(handler.mediaItem.value?.id, 'two');
      expect(
        handler.playbackState.value.controls.last.androidIcon,
        endsWith('shuffle'),
      );
      expect(handler.playbackState.value.controls.last.label, 'Shuffle off');
      expect(handler.playbackState.value.playing, isTrue);
      expect(_resumed, resumed);
    },
  );

  test(
    'shuffle plays the published queue and off restores the original order',
    () async {
      final tracks = [
        for (var i = 0; i < 8; i++)
          PlayableMedia(
            id: '$i',
            source: '/$i.flac',
            title: '$i',
            artist: 'Artist',
          ),
      ];
      await handler.setQueueAndPlay(tracks, initialIndex: 3);
      await handler.setShuffleMode(AudioServiceShuffleMode.all);
      final planned = handler.queue.value.map((item) => item.id).toList();
      expect(planned.first, '3');
      expect(planned.toSet(), tracks.map((item) => item.id).toSet());
      for (var i = 1; i < planned.length; i++) {
        await handler.skipToNext();
        expect(handler.mediaItem.value?.id, planned[i]);
        expect(_source, '/${planned[i]}.flac');
        expect(handler.queue.value.map((item) => item.id), planned);
      }
      final last = handler.mediaItem.value;
      final resumes = _resumed.length;
      await handler.setShuffleMode(AudioServiceShuffleMode.none);
      expect(
        handler.queue.value.map((item) => item.id),
        tracks.map((item) => item.id),
      );
      expect(handler.mediaItem.value, last);
      expect(handler.playbackState.value.queueIndex, int.parse(planned.last));
      expect(_resumed.length, resumes);
      await handler.setShuffleMode(AudioServiceShuffleMode.all);
      expect(handler.queue.value.first.id, planned.last);
      expect(handler.mediaItem.value, last);
    },
  );

  test(
    'automatic completion follows shuffle order and respects repeat off',
    () async {
      await handler.setQueueAndPlay(_tracks);
      await handler.setShuffleMode(AudioServiceShuffleMode.all);
      final planned = handler.queue.value.map((item) => item.id).toList();
      for (var i = 1; i < planned.length; i++) {
        await _complete();
        await _until(
          () =>
              handler.mediaItem.value?.id == planned[i] &&
              handler.playbackState.value.processingState ==
                  AudioProcessingState.ready,
        );
      }
      await _complete();
      await _until(
        () =>
            handler.playbackState.value.processingState ==
            AudioProcessingState.completed,
      );
      expect(handler.mediaItem.value?.id, planned.last);
      expect(handler.queue.value.map((item) => item.id), planned);
    },
  );

  test('repeat all plays each shuffled pass in a new order', () async {
    await handler.setQueueAndPlay(_passTracks);
    await handler.setShuffleMode(AudioServiceShuffleMode.all);
    await handler.setRepeatMode(AudioServiceRepeatMode.all);
    final planned = handler.queue.value.map((item) => item.id).toList();
    bool ready() =>
        handler.playbackState.value.processingState ==
        AudioProcessingState.ready;
    for (var i = 1; i < planned.length; i++) {
      await _complete();
      await _until(() => handler.mediaItem.value?.id == planned[i] && ready());
    }
    await _complete();
    await _until(
      () =>
          handler.playbackState.value.queueIndex == 0 &&
          handler.mediaItem.value?.id != planned.last &&
          ready(),
    );
    final pass = handler.queue.value.map((item) => item.id).toList();
    expect(handler.mediaItem.value?.id, pass.first);
    expect(pass.toSet(), planned.toSet());
    expect(pass, isNot(orderedEquals(planned)));
    await handler.skipToPrevious();
    expect(handler.mediaItem.value?.id, planned.last);
    await handler.setShuffleMode(AudioServiceShuffleMode.none);
    expect(handler.queue.value.map((item) => item.id), [
      for (final track in _passTracks) track.id,
    ]);
  });

  test(
    'shuffle restoration retains duplicate entries and explicit queue edits',
    () async {
      await handler.setQueueAndPlay([
        _tracks[0],
        _tracks[0],
        _tracks[1],
        _tracks[2],
      ]);
      await handler.setShuffleMode(AudioServiceShuffleMode.all);
      await handler.enqueue(
        const PlayableMedia(
          id: 'next',
          source: '/next.flac',
          title: 'Next',
          artist: '',
        ),
        playNext: true,
      );
      await handler.enqueueAll([
        const PlayableMedia(
          id: 'last',
          source: '/last.flac',
          title: 'Last',
          artist: '',
        ),
      ]);
      expect(handler.queue.value[1].id, 'next');
      await handler.onSourceDeleted('/two.flac');
      await handler.setShuffleMode(AudioServiceShuffleMode.none);
      expect(handler.queue.value.map((item) => item.id), [
        'one',
        'next',
        'one',
        'three',
        'last',
      ]);
      expect(handler.playbackState.value.queueIndex, 0);
    },
  );

  group('no duplicates in queue', () {
    const four = PlayableMedia(
      id: 'four',
      source: '/four.flac',
      title: 'Four',
      artist: 'Artist',
    );

    void setNoDuplicates(bool enabled) => musicPlayerRuntime.configure(
      musicPlayerRuntime.settings.copyWith(queueNoDuplicates: enabled),
    );

    List<String> ids() => [for (final item in handler.queue.value) item.id];

    setUp(() {
      setNoDuplicates(true);
      addTearDown(() => setNoDuplicates(false));
    });

    test('Play next and Add to queue move an upcoming entry', () async {
      await handler.setQueueAndPlay([..._tracks, four]);
      await handler.enqueue(four, playNext: true);
      expect(ids(), ['one', 'four', 'two', 'three']);
      await handler.enqueue(_tracks[1]);
      expect(ids(), ['one', 'four', 'three', 'two']);
      expect(handler.playbackState.value.queueIndex, 0);
      expect(handler.mediaItem.value?.id, 'one');
    });

    test('the current and played songs are queued again', () async {
      await handler.setQueueAndPlay(_tracks);
      await handler.skipToQueueItem(1);
      await handler.enqueueAll([_tracks[0], _tracks[1]]);
      expect(ids(), ['one', 'two', 'three', 'one', 'two']);
      expect(handler.playbackState.value.queueIndex, 1);
      expect(handler.mediaItem.value?.id, 'two');
    });

    test('adding many keeps each song once, in the order given', () async {
      await handler.setQueueAndPlay(_tracks);
      await handler.enqueueAll([four, _tracks[2], four], playNext: true);
      expect(ids(), ['one', 'four', 'three', 'two']);
    });

    test('a song matches by its source, whatever its id', () async {
      await handler.setQueueAndPlay(_tracks);
      await handler.enqueue(
        const PlayableMedia(
          id: 'library-3',
          source: '/three.flac',
          title: 'Three',
          artist: 'Artist',
        ),
        playNext: true,
      );
      expect(ids(), ['one', 'library-3', 'two']);
    });

    test('shuffle keeps one entry, also once unshuffled', () async {
      await handler.setQueueAndPlay(_tracks);
      await handler.setShuffleMode(AudioServiceShuffleMode.all);
      final current = handler.mediaItem.value!.id;
      final upcoming = ids().skip(1).first;
      await handler.enqueue(
        _tracks.firstWhere((track) => track.id == upcoming),
      );
      expect(ids().where((id) => id == upcoming), hasLength(1));
      expect(ids().last, upcoming);
      await handler.setShuffleMode(AudioServiceShuffleMode.none);
      expect(ids().toSet(), {'one', 'two', 'three'});
      expect(ids(), hasLength(3));
      expect(handler.mediaItem.value!.id, current);
    });

    test('off: a second copy is queued', () async {
      setNoDuplicates(false);
      await handler.setQueueAndPlay(_tracks);
      await handler.enqueue(_tracks[1]);
      expect(ids(), ['one', 'two', 'three', 'two']);
    });
  });

  test(
    'queue removal preserves duplicates, current audio and unshuffled order',
    () async {
      await handler.setQueueAndPlay([
        _tracks[0],
        _tracks[0],
        _tracks[1],
        _tracks[2],
      ]);
      final original = List.of(handler.queue.value);
      await handler.setShuffleMode(AudioServiceShuffleMode.all);
      handler.removeQueuedItem(original[1]);
      handler.removeQueuedItem(original[1]); // A stale swipe is harmless.
      handler.removeQueuedItem(
        original[0],
      ); // The playing occurrence is protected.
      await handler.setShuffleMode(AudioServiceShuffleMode.none);
      expect(handler.queue.value.map((item) => item.id), [
        'one',
        'two',
        'three',
      ]);
      expect(_resumed, ['/one.flac']);
      await handler.skipToNext();
      handler.removeQueuedItem(original[0]);
      expect(handler.playbackState.value.queueIndex, 0);
      expect(handler.mediaItem.value?.id, 'two');
      expect(_source, '/two.flac');
    },
  );

  test(
    'removing an earlier row during preparation preserves duration probing',
    () async {
      native.emitsDuration = false;
      final gate = _hold('/three.flac');
      final loading = handler.setQueueAndPlay(_tracks, initialIndex: 2);
      await _until(() => _opening);
      handler.removeQueuedItem(handler.queue.value.first);
      gate.complete();
      await loading;
      await _until(
        () => handler.mediaItem.value?.duration == const Duration(seconds: 60),
      );
      expect(handler.playbackState.value.queueIndex, 1);
      expect(handler.mediaItem.value?.id, 'three');
      expect(_resumed, ['/three.flac']);
    },
  );

  test('restored shuffle can return to the saved original order', () async {
    await handler.restoreSession(
      items: [_tracks[1], _tracks[2], _tracks[0]],
      index: 1,
      position: const Duration(seconds: 12),
      shuffle: true,
      originalOrder: [1, 2, 0],
    );
    await handler.setShuffleMode(AudioServiceShuffleMode.none);
    expect(handler.queue.value.map((item) => item.id), ['one', 'two', 'three']);
    expect(handler.mediaItem.value?.id, 'three');
    expect(handler.playbackState.value.queueIndex, 2);
    expect(handler.playbackState.value.position.inSeconds, 12);
    expect(_resumed, isEmpty);
  });

  test(
    'notification favorite retains clicked track and ignores double taps',
    () async {
      final save = Completer<void>();
      final selected = <String>[];
      configurePlaybackNotification(
        presentation: const PlaybackNotification(mornye: true),
        toggleFavorite: (item) async {
          selected.add(item.id);
          await save.future;
          return true;
        },
      );
      handler.mediaItem.add(_tracks.first.toMediaItem());
      final first = handler.customAction(PlaybackNotification.favoriteAction);
      handler.mediaItem.add(_tracks.last.toMediaItem());
      await handler.customAction(PlaybackNotification.favoriteAction);
      expect(selected, ['one']);
      save.complete();
      await first;
      expect(
        handler.playbackState.value.controls.first.androidIcon,
        endsWith('ic_notification_star'),
        reason:
            'Completing a favorite for the old track must not star the next one',
      );
      await handler.customAction(PlaybackNotification.favoriteAction);
      expect(selected, ['one', 'three']);
      expect(
        handler.playbackState.value.controls.first.androidIcon,
        endsWith('ic_notification_star_filled'),
      );
    },
  );

  test('Material favorites refresh without a UI rebuild', () async {
    var loved = false;
    configurePlaybackNotification(
      presentation: const PlaybackNotification(
        favoriteLabel: 'Add to Loved',
        unfavoriteLabel: 'Remove from Loved',
      ),
      toggleFavorite: (_) async => loved = !loved,
    );
    await handler.restoreSession(
      items: _tracks,
      index: 0,
      position: const Duration(seconds: 12),
      shuffle: false,
    );
    await handler.customAction(PlaybackNotification.favoriteAction);
    expect(
      handler.playbackState.value.controls.first.androidIcon,
      endsWith('ic_notification_star_filled'),
    );
    expect(
      handler.playbackState.value.controls.first.label,
      'Remove from Loved',
    );
    expect(
      handler.playbackState.value.updatePosition,
      const Duration(seconds: 12),
    );

    await handler.customAction(PlaybackNotification.favoriteAction);
    expect(
      handler.playbackState.value.controls.first.androidIcon,
      endsWith('ic_notification_star'),
    );
    expect(handler.playbackState.value.controls.first.label, 'Add to Loved');
    expect(_resumed, isEmpty);
  });

  test('failed favorite save leaves the notification icon unchanged', () async {
    configurePlaybackNotification(
      presentation: const PlaybackNotification(mornye: true),
      toggleFavorite: (_) async => throw StateError('Save failed'),
    );
    handler.mediaItem.add(_tracks.first.toMediaItem());
    await handler.customAction(PlaybackNotification.favoriteAction);
    expect(
      handler.playbackState.value.controls.first.androidIcon,
      endsWith('ic_notification_star'),
    );
  });

  group('at double speed', () {
    setUp(
      () => musicPlayerRuntime.configure(
        musicPlayerRuntime.settings.copyWith(playbackSpeed: 2),
      ),
    );
    tearDown(
      () => musicPlayerRuntime.configure(
        musicPlayerRuntime.settings.copyWith(playbackSpeed: 1),
      ),
    );

    fakeTimeTest(
      'the session reports each new speed from where it was',
      () async {
        await handler.setQueueAndPlay(_tracks);
        engine.position = const Duration(seconds: 10);
        await Future<void>.delayed(const Duration(seconds: 1));
        final before = handler.playbackState.value.position;
        musicPlayerRuntime.configure(
          musicPlayerRuntime.settings.copyWith(playbackSpeed: 0.5),
        );
        final state = handler.playbackState.value;
        expect(state.speed, 0.5);
        expect(state.updatePosition, greaterThanOrEqualTo(before));
        await Future<void>.delayed(const Duration(milliseconds: 50));
        expect(_speed, 0.5);
        expect(playbackTempoSupport.value, isNot(PlaybackTempoSupport.none));
      },
    );
  });
}
