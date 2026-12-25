part of 'music_player_service.dart';

/// Creates the clocks that time AutoMix fades, its start, audio-progress
/// checks and the position ticks that feed them. Only tests replace it, to
/// run transitions on a fake clock.
Stopwatch Function() autoMixStopwatch = Stopwatch.new;

// Plans, positions and leads are song time, which passes [playbackSpeed]
// times faster than the clock that times fades and waits. AutoMix and
// gapless playback run only on decks that apply the speed.

/// Song time that passes in [clock].
Duration _songTime(Duration clock) => clock * playbackSpeed.value;

/// Clock time [song] takes to play.
Duration _clockTime(Duration song) => song * (1 / playbackSpeed.value);

/// A lead before a song's end, in song time, that still leaves at least
/// [lead] of clock time to prepare above normal speed.
Duration _songLead(Duration lead) => lead * max(1.0, playbackSpeed.value);

/// A stopwatch in song time. It adds up each interval at the speed of the
/// moment, so a speed change during a fade carries on from where it was.
class _SongClock {
  final Stopwatch _clock = autoMixStopwatch()..start();
  Duration _read = Duration.zero;
  Duration _song = Duration.zero;

  Duration get elapsed {
    final now = _clock.elapsed;
    _song += _songTime(now - _read);
    _read = now;
    return _song;
  }
}

/// Owns only the extra deck and transition work. The ordinary player remains
/// the sole transport when AutoMix is disabled or a transition cannot be made.
class _MusicAutoMix {
  _MusicAutoMix(this.handler, this.analyzer, this.renderer);

  /// How long before the end of a song its mix is prepared. A plan starts
  /// within the last minute (the longest fade), which leaves preparation
  /// at least 90 s, and a song skipped earlier prepares nothing. Song time
  /// at normal speed; it grows with a faster speed ([_songLead]).
  static const lead = Duration(seconds: 150);

  /// How far a start computed from a new position may move before the
  /// start timer is set again.
  static const _startTolerance = Duration(milliseconds: 20);

  final MusicPlayerHandler handler;
  final AutoMixAnalyzer analyzer;
  final AutoMixEffectRenderer renderer;
  final _preparationPins = <int, Set<String>>{};
  final _mixPins = <String>{};
  PlaybackDeck? _prepared;
  PlaybackDeck? _outgoing;
  PlaybackDeck? _effectDry;
  PlaybackDeck? _effectPrepared;
  RenderedMixTail? _effectTail;
  AutoMixPlan? _plan;
  PlayableMedia? _next;
  String? _nextPath;
  Duration? _nextDuration;
  String? _attempt;
  int _nextIndex = -1;
  int _queueRevision = -1;
  int _playGeneration = -1;
  int _generation = 0;
  int _cancelling = 0;
  bool _preparing = false;
  bool _starting = false;
  double _incomingVolume = 1;

  /// The deck whose engine holds a planned or running mix of its own.
  ClipPlaybackDeck? _nativeDeck;
  DeckMix? _queuedMix;

  /// The live effect graph still to install, and where the plan wants it.
  ({String filters, Duration at})? _effects;

  /// How long before the mix its live effects go in: past the audio the
  /// engine has decoded ahead.
  static const _effectLead = Duration(seconds: 2);

  /// The incoming deck's rate, relative to [playbackSpeed]: 1 plays at the
  /// listener's speed (every deck multiplies its rate by it).
  double rate = 1;
  final Stopwatch _clock = autoMixStopwatch()..start();
  Timer? _startTimer;
  Duration _startDue = Duration.zero;
  Timer? _fadeTimer;
  Future<void> _fadeWrite = Future<void>.value();
  bool _writing = false;

  void _setStatus(AutoMixStatus status) {
    if (identical(musicPlayerRuntime.handler, handler)) {
      autoMixStatus.value = status;
    }
  }

  void _setPreparing(bool preparing) {
    _preparing = preparing;
    if (identical(musicPlayerRuntime.handler, handler)) {
      autoMixPreparing.value = preparing;
    }
  }

  String _beatSummary(AutoMixBeatGrid? grid) => grid == null
      ? 'unavailable'
      : '${grid.bpm.toStringAsFixed(2)} BPM/${grid.confidence.toStringAsFixed(3)} confidence';

  /// The engine under [deck], by name: release builds obfuscate type names.
  static String _engineName(PlaybackDeck deck) => switch (deck) {
    ClipPlaybackDeck(:final inner) => _engineName(inner),
    SwitchingPlaybackDeck(:final activeDeck) => _engineName(activeDeck),
    AudioplayersPlaybackDeck() => 'audioplayers',
    Media3PlaybackDeck() => 'media3',
    _ => 'other',
  };

  Set<String> get pinnedPaths => {
    ..._mixPins,
    for (final paths in _preparationPins.values) ...paths,
  };

  bool get _canMix =>
      !handler._cast.active &&
      handler._settings.autoMix &&
      !handler._settings.usbBitPerfect &&
      !handler._player.isDirect &&
      !handler._disposed &&
      handler._sourceReady &&
      !handler._userPaused &&
      !handler._interruptionActive &&
      handler._player.state == PlaybackDeckState.playing &&
      handler._repeatMode != AudioServiceRepeatMode.one &&
      // The song plays to its end; a mix would cut it short.
      !handler._sleepAtEndOfSong &&
      // The analysis and the mix deck read whole files, not a CUE track.
      !handler._playsCueTrack &&
      handler._media.length > 1 &&
      handler._currentKind.isSong;

  /// A crossfade is audible: the incoming song already counts as current.
  bool get crossfading => _fadeTimer != null;

  /// The next song continues the current one's album and albums play
  /// straight: that boundary is left to gapless or the ordinary transition.
  bool get playsAlbumStraight {
    final index = handler._index;
    final media = handler._media;
    return handler._settings.autoMixAlbumsStraight &&
        index >= 0 &&
        index + 1 < media.length &&
        continuesAlbum(media[index], media[index + 1]);
  }

  static bool _isUrl(String path) =>
      const {'http', 'https'}.contains(Uri.tryParse(path)?.scheme);

  bool _current(int generation) =>
      generation == _generation &&
      _canMix &&
      _playGeneration == handler._playRequestGeneration &&
      _queueRevision == handler._sessionQueueRevision &&
      !playsAlbumStraight;

  /// Whether [onPosition] would act on a position near [estimate]: a planned
  /// mix times its start from every position, and a song not yet planned
  /// starts its analysis once [lead] remains. A second of slack keeps the
  /// tick that crosses [lead] read. Keep in step with the early returns of
  /// [onPosition].
  bool wantsPosition(Duration estimate) {
    if (_queuedMix != null) return true;
    if (!_canMix || _cancelling > 0 || _starting || _fadeTimer != null) {
      return false;
    }
    if (_plan != null) return true;
    if (_preparing || playsAlbumStraight) return false;
    final duration = handler.mediaItem.value?.duration;
    return duration != null &&
        duration >= const Duration(seconds: 20) &&
        duration - estimate <=
            _songLead(lead) + _songTime(const Duration(seconds: 1)) &&
        _attempt !=
            '${handler._playRequestGeneration}:${handler._sessionQueueRevision}';
  }

  /// Takes back a mix the engine would start by itself, once it is no longer
  /// the one to make: the engine does not wait for a position tick.
  void revalidate() {
    final generation = _generation;
    scheduleMicrotask(() {
      if (_queuedMix != null &&
          generation == _generation &&
          !_current(generation)) {
        unawaited(cancel());
      }
    });
  }

  void onPosition(Duration position) {
    final queued = _queuedMix;
    if (queued != null) {
      if (!_current(_generation) ||
          queued.limitSum != playbackEqualizer.value.enabled) {
        unawaited(cancel());
        return;
      }
      final effects = _effects;
      if (effects != null && position >= effects.at) {
        _effects = null;
        _nativeDeck?.mixer?.setOutgoingFilters(effects.filters);
      }
      return;
    }
    if (!_canMix || _cancelling > 0 || _starting || _fadeTimer != null) return;
    final plan = _plan;
    if (plan != null) {
      if (!_current(_generation)) {
        unawaited(cancel());
        return;
      }
      final delay = _clockTime(plan.start - position);
      final wait = delay.isNegative ? Duration.zero : delay;
      final due = _clock.elapsed + wait;
      // Positions follow the clock, so most ticks confirm the timer set.
      if ((_startTimer?.isActive ?? false) &&
          (due - _startDue).abs() <= _startTolerance) {
        return;
      }
      _startTimer?.cancel();
      _startDue = due;
      final generation = _generation;
      _startTimer = Timer(wait, () {
        if (_current(generation)) unawaited(_start(generation));
      });
      return;
    }
    // Decided before any analysis, so the analyzer, renderer and phase lock
    // never start for this boundary.
    if (_preparing || playsAlbumStraight) return;
    final duration = handler.mediaItem.value?.duration;
    if (duration == null ||
        duration < const Duration(seconds: 20) ||
        duration - position > _songLead(lead)) {
      return;
    }
    final key =
        '${handler._playRequestGeneration}:${handler._sessionQueueRevision}';
    if (_attempt == key) return;
    _attempt = key;
    unawaited(_prepare(duration));
  }

  Future<void> _prepare(Duration duration) async {
    _setPreparing(true);
    final generation = ++_generation;
    _playGeneration = handler._playRequestGeneration;
    _queueRevision = handler._sessionQueueRevision;
    final index = handler._index;
    final nextIndex = index + 1 < handler._media.length
        ? index + 1
        : handler._repeatMode == AudioServiceRepeatMode.all
        ? handler._repeatPassStart()
        : -1;
    final pins = <String>{};
    _preparationPins[generation] = pins;
    PlaybackDeck? deck;
    PlaybackDeck? effectDeck;
    RenderedMixTail? effectTail;
    final options = handler._settings.autoMixOptions;
    try {
      if (nextIndex < 0 || nextIndex == index || index < 0) return;
      final current = handler._media[index];
      final next = handler._media[nextIndex];
      if (current.isNetwork || next.isNetwork) return;
      if (isCueVirtualPath(next.source)) return;
      // Only songs mix: a station has no end, and an episode or audiobook
      // file is heard to its last word.
      if (!current.kind.isSong || !next.kind.isSong) return;
      // Both decks play at one speed and pitch; a song keeping another
      // starts on its own after the ordinary transition.
      if (!handler._sameTempo(current, next)) return;
      final currentPath = await handler._resolveSource(current);
      if (currentPath == null || !_current(generation)) return;
      pins.add(currentPath);
      final nextPath = await handler._resolveSource(next);
      if (nextPath == null || !_current(generation)) return;
      // A song a paired phone is still sending (or sending again, its
      // received copy gone) streams from a URL, which neither the mix deck
      // nor the analysis opens.
      if (_isUrl(currentPath) || _isUrl(nextPath)) return;
      pins.add(nextPath);
      final player = handler._player;
      if (player is ClipPlaybackDeck && player.mixer != null) {
        await _queueNative(
          generation,
          player,
          current: current,
          next: next,
          nextIndex: nextIndex,
          paths: (currentPath, nextPath),
          duration: duration,
          pins: pins,
        );
        return;
      }
      deck = handler._createDeck(
        'music-mix-$generation-${DateTime.now().microsecondsSinceEpoch}',
      );
      handler._listenToPlayer(deck);
      _rememberSourceFormat(deck, nextPath, next);
      await deck.configureOutput();
      await deck.setVolume(0);
      if (!_current(generation)) return;
      await deck.setFileSource(nextPath);
      if (!_current(generation)) return;
      final nextDuration =
          await deck.getDuration() ?? next.duration ?? Duration.zero;
      final offset = options.outroWindowOffset(
        duration,
        AutoMixAnalyzer.windowSeconds,
      );
      final outro = await analyzer.analyzeTransition(
        currentPath,
        offset: offset,
        matching: options.matching,
      );
      if (!_current(generation)) return;
      final intro = await analyzer.analyzeTransition(
        nextPath,
        matching: options.matching,
      );
      if (!_current(generation)) return;
      final plan = AutoMixPlan.create(
        outgoingDuration: duration,
        incomingDuration: nextDuration,
        outro: outro,
        intro: intro,
        outroOffset: offset,
        options: options,
      );
      if (plan == null) return;
      await deck.seek(plan.incomingStart);
      await deck.setPlaybackRate(plan.rate);
      final volume = await handler._normalizationVolumeFor(
        nextPath,
        cacheKey: next.isContentUri ? next.source : null,
      );
      if (!_current(generation)) return;
      if (options.hasEffects || plan.assisted) {
        effectTail = await renderer.render(
          currentPath,
          start: plan.start,
          duration: plan.duration,
          options: options,
          bassHandoff: plan.assisted,
        );
        if (!_current(generation)) return;
        if (effectTail != null) {
          effectDeck = handler._dependencies.createDeck(
            'music-effect-$generation-${DateTime.now().microsecondsSinceEpoch}',
          );
          handler._listenToPlayer(effectDeck);
          try {
            await effectDeck.configureOutput();
            await effectDeck.setVolume(0);
            await effectDeck.setFileSource(effectTail.path);
          } catch (error) {
            _log.w('AutoMix effect preparation fallback: $error');
            await handler._disposeDeck(effectDeck);
            await effectTail.dispose();
            effectDeck = null;
            effectTail = null;
          }
          if (!_current(generation)) return;
        }
      }
      _effectPrepared = effectDeck;
      _effectTail = effectTail;
      effectDeck = null;
      effectTail = null;
      _prepared = deck;
      deck = null;
      _next = next;
      _nextIndex = nextIndex;
      _nextPath = nextPath;
      _nextDuration = nextDuration;
      _incomingVolume = volume;
      _mixPins.addAll(pins);
      _plan = plan;
      _log.d(
        'AutoMix prepared (${plan.beatMatched ? 'beat matched' : 'crossfade'}, '
        'rate=${plan.rate.toStringAsFixed(3)}, '
        'fallback=${plan.fallbackReason?.name ?? 'none'}, '
        'assisted=${plan.assisted}, '
        'outro=${_beatSummary(outro)}, intro=${_beatSummary(intro)}, '
        'formats=${current.format ?? 'unknown'}->${next.format ?? 'unknown'})',
      );
      final position = await handler._player.getCurrentPosition();
      if (position != null && _current(generation)) onPosition(position);
    } catch (error) {
      _log.w('AutoMix preparation skipped: $error');
    } finally {
      if (deck != null) await handler._disposeDeck(deck);
      if (effectDeck != null) await handler._disposeDeck(effectDeck);
      if (effectTail != null) await effectTail.dispose();
      _preparationPins.remove(generation);
      if (generation == _generation) _setPreparing(false);
      await handler._cleanupPendingResolvedPaths();
    }
  }

  /// Plans the mix and hands it to the engine, which starts it by itself: no
  /// second deck, rendered tail, start timer or position correction.
  Future<void> _queueNative(
    int generation,
    ClipPlaybackDeck player, {
    required PlayableMedia current,
    required PlayableMedia next,
    required int nextIndex,
    required (String, String) paths,
    required Duration duration,
    required Set<String> pins,
  }) async {
    final (currentPath, nextPath) = paths;
    final options = handler._settings.autoMixOptions;
    final nextDuration =
        await player.mixer!.probeDuration(nextPath) ??
        next.duration ??
        Duration.zero;
    if (!_current(generation)) return;
    final offset = options.outroWindowOffset(
      duration,
      AutoMixAnalyzer.windowSeconds,
    );
    final outro = await analyzer.analyzeTransition(
      currentPath,
      offset: offset,
      matching: options.matching,
    );
    if (!_current(generation)) return;
    final intro = await analyzer.analyzeTransition(
      nextPath,
      matching: options.matching,
    );
    if (!_current(generation)) return;
    final plan = AutoMixPlan.create(
      outgoingDuration: duration,
      incomingDuration: nextDuration,
      outro: outro,
      intro: intro,
      outroOffset: offset,
      options: options,
    );
    if (plan == null) return;
    final volume = await handler._normalizationVolumeFor(
      nextPath,
      cacheKey: next.isContentUri ? next.source : null,
    );
    if (!_current(generation)) return;
    final position = await player.getCurrentPosition();
    if (position == null || !_current(generation)) return;
    // Too late to start once the song ends within half a second.
    if (duration - position <= _songTime(const Duration(milliseconds: 500))) {
      return;
    }
    // A plan already passed is fitted into what is left of the outro.
    final soonest = position + _songTime(const Duration(milliseconds: 200));
    final start = plan.start > soonest ? plan.start : soonest;
    final left = duration - start;
    final fade = left < plan.duration ? left : plan.duration;
    final mix = DeckMix(
      start: start,
      duration: fade,
      incomingStart: plan.incomingStart,
      rate: plan.rate,
      volume: volume,
      limitSum: playbackEqualizer.value.enabled,
    );
    _rememberSourceFormat(player, nextPath, next);
    final playGeneration = _playGeneration;
    _nativeDeck = player;
    _queuedMix = mix;
    _next = next;
    _mixPins.addAll(pins);
    _effects = options.hasEffects || plan.assisted
        ? (
            filters: autoMixLiveFilters(
              options,
              start: start,
              duration: fade,
              bassHandoff: plan.assisted,
            ),
            at: start - _songTime(_effectLead),
          )
        : null;
    var queued = false;
    try {
      queued = await player.queueMix(
        nextPath,
        mix,
        onStarted: () => _nativeStarted(
          generation,
          playGeneration,
          player,
          plan,
          mix,
          next: next,
          nextIndex: nextIndex,
          nextPath: nextPath,
          nextDuration: nextDuration,
        ),
      );
    } finally {
      if (!queued && identical(_queuedMix, mix)) _clearNative();
    }
    if (!queued) return;
    _log.d(
      'AutoMix queued (${plan.beatMatched ? 'beat matched' : 'crossfade'}, '
      'rate=${plan.rate.toStringAsFixed(3)}, '
      'fallback=${plan.fallbackReason?.name ?? 'none'}, '
      'assisted=${plan.assisted}, '
      'outro=${_beatSummary(outro)}, intro=${_beatSummary(intro)}, '
      'formats=${current.format ?? 'unknown'}->${next.format ?? 'unknown'})',
    );
    if (identical(_queuedMix, mix)) onPosition(position);
  }

  void _clearNative() {
    _nativeDeck = null;
    _queuedMix = null;
    _next = null;
    _effects = null;
    _mixPins.clear();
  }

  /// The engine's mix became audible: the next song is the current one now,
  /// also when this mix was just being taken back. An action that came first
  /// ends the mix at once and goes on with the new song.
  void _nativeStarted(
    int generation,
    int playGeneration,
    ClipPlaybackDeck player,
    AutoMixPlan plan,
    DeckMix mix, {
    required PlayableMedia next,
    required int nextIndex,
    required String nextPath,
    required Duration nextDuration,
  }) {
    if (handler._disposed || !identical(handler._player, player)) return;
    final overtaken =
        generation != _generation || handler._overtook(playGeneration);
    _queuedMix = null;
    _next = null;
    _effects = null;
    final index = handler._startedIndex(player, next, nextIndex);
    if (index == null) {
      _endNative(player);
      return;
    }
    _becomeCurrent(
      index,
      next: next,
      path: nextPath,
      duration: nextDuration,
      volume: mix.volume,
      nextRate: plan.rate,
      position: plan.incomingStart,
      status: plan.beatMatched
          ? AutoMixStatus.mixing
          : AutoMixStatus.crossfading,
      overtaken: overtaken,
    );
    if (overtaken) {
      _endNative(player);
      handler._dropPreparations();
      return;
    }
    _log.d('AutoMix started by the engine');
    final songClock = _SongClock();
    _fadeTimer = Timer.periodic(const Duration(milliseconds: 40), (_) {
      if (generation != _generation) return;
      final elapsed = songClock.elapsed;
      // The engine fades; only the tempo and the status are left to follow.
      final levels = autoMixEnvelope(
        elapsed,
        plan,
        fadeDuration: mix.duration,
        limitSummedGain: mix.limitSum,
      );
      if ((levels.rate - rate).abs() > 0.001 || levels.complete) {
        player.mixer?.setMixRate(levels.rate);
        rate = levels.rate;
      }
      if (elapsed >= mix.duration) _setStatus(AutoMixStatus.idle);
      if (levels.complete) {
        _fadeTimer?.cancel();
        _fadeTimer = null;
        rate = 1;
        _clearNative();
        unawaited(handler._cleanupPendingResolvedPaths());
        handler._broadcastState();
      }
    });
  }

  void _endNative(ClipPlaybackDeck player) {
    player.mixer?.finishMix();
    rate = 1;
    _clearNative();
    _setStatus(AutoMixStatus.idle);
  }

  /// Makes the song a mix brings in the current one. With [overtaken] an
  /// action is under way, which applies to that song.
  void _becomeCurrent(
    int index, {
    required PlayableMedia next,
    required String path,
    required Duration? duration,
    required double volume,
    required double nextRate,
    required Duration position,
    required AutoMixStatus status,
    bool overtaken = false,
  }) {
    _setStatus(status);
    // An index at or before the current one wraps to a new repeat-all pass.
    final current = index > handler._index
        ? index
        : handler._beginRepeatPass(index);
    handler._index = current;
    if (!overtaken) handler._playRequestGeneration++;
    handler._recordPlayHistory(current);
    handler._normalizationVolume = volume;
    handler._activeResolvedPath = next.isContentUri ? path : null;
    handler._pendingRestorePosition = null;
    handler._failures.started(next, path);
    rate = nextRate;
    handler._runtime.personalization.begin(_learningTrack(next));
    handler._playbackInstance++;
    handler._covers.publish(
      handler
          ._toMediaItem(next, resolvedSource: next.isContentUri ? path : null)
          .copyWith(duration: duration),
    );
    handler._applyItemSpeed(next);
    handler._covers
      ..fetchFor(next)
      ..fetchAhead();
    // A song without a listed cover shows its embedded one, as when it
    // starts without a mix.
    unawaited(
      handler._recoverEmbeddedArtwork(next, handler._playRequestGeneration),
    );
    handler._broadcastPosition(position, force: true);
    handler._broadcastState(
      playerState: overtaken && handler._startsPaused
          ? PlaybackDeckState.paused
          : PlaybackDeckState.playing,
    );
    unawaited(handler._persistSession(position: position));
  }

  Future<void> _start(int generation) async {
    final incoming = _prepared;
    final next = _next;
    var plan = _plan;
    if (incoming == null ||
        next == null ||
        plan == null ||
        !_current(generation)) {
      return;
    }
    if (_nextIndex >= handler._media.length ||
        !identical(handler._media[_nextIndex], next)) {
      return;
    }
    _starting = true;
    try {
      final position = await handler._player.getCurrentPosition();
      if (!_current(generation) || position == null) return;
      final delta = position - plan.start;
      if (delta < const Duration(milliseconds: -40)) {
        _starting = false;
        onPosition(position);
        return;
      }
      final outgoingEnd =
          handler.mediaItem.value?.duration ?? plan.start + plan.duration;
      // Too late to start once the song ends within half a second.
      if (outgoingEnd - position <=
          _songTime(const Duration(milliseconds: 500))) {
        await _abandonStart(generation);
        return;
      }
      final incomingPosition = await incoming.getCurrentPosition();
      if (!_current(generation)) return;
      await incoming.resume();
      var audiblePosition = await _waitForProgress(
        incoming,
        incomingPosition ?? plan.incomingStart,
        generation,
      );
      if (audiblePosition != null && plan.beatMatched) {
        final alignment = await _alignIncoming(
          incoming,
          handler._player,
          plan,
          audiblePosition,
          generation,
        );
        audiblePosition = alignment?.position;
        if (alignment != null && !alignment.aligned) {
          if (!_current(generation)) return;
          await incoming.setPlaybackRate(1);
          plan = plan.withoutBeatMatching();
          _log.w(
            'AutoMix alignment could not be verified; using unstretched crossfade',
          );
        }
      }
      if (!_current(generation)) return;
      if (audiblePosition == null) {
        _log.w('AutoMix standby did not advance; keeping the current song');
        await _abandonStart(generation);
        return;
      }
      final original = handler._player;
      final outgoingVolume = handler._normalizationVolume;
      var outgoing = original;
      final effectDeck = _effectPrepared;
      if (effectDeck != null) {
        try {
          final livePosition = await original.getCurrentPosition() ?? position;
          if (!_current(generation)) return;
          final effectOffset = livePosition - plan.start;
          final effectStart = effectOffset.isNegative
              ? Duration.zero
              : effectOffset;
          await effectDeck.seek(effectStart);
          if (!_current(generation)) return;
          await effectDeck.resume();
          if (!_current(generation)) return;
          // The render opens with the same dry audio as the live deck. Hand
          // over only once it is audibly playing and aligned: fading the live
          // deck out on resume left a gap while the effect decoder started,
          // and its late start then doubled the music.
          if (await _waitForProgress(effectDeck, effectStart, generation) ==
              null) {
            throw StateError('Effect deck did not start');
          }
          if (!await _alignEffect(
            effectDeck,
            original,
            plan,
            generation,
            tolerance: Duration(milliseconds: plan.beatMatched ? 20 : 50),
          )) {
            if (!_current(generation)) return;
            throw StateError('Effect deck could not be aligned');
          }
          outgoing = effectDeck;
          _effectDry = original;
        } catch (error) {
          if (!_current(generation)) return;
          _log.w('AutoMix effect fallback: $error');
          await handler._disposeDeck(effectDeck);
          await _effectTail?.dispose();
          _effectTail = null;
        }
        _effectPrepared = null;
      }
      final outgoingPosition = await original.getCurrentPosition() ?? position;
      if (!_current(generation)) return;
      final remaining = outgoingEnd - outgoingPosition;
      // Native resume acknowledges a command before audio necessarily starts.
      // Keep the old song at full gain until the new decoder advances, then
      // fit the overlap into the remaining outro instead of fading into silence.
      final fadeDuration = remaining <= Duration.zero
          ? const Duration(milliseconds: 40)
          : remaining < plan.duration
          ? remaining
          : plan.duration;
      _outgoing = outgoing;
      _prepared = null;
      _plan = null;
      handler._player = incoming;
      _becomeCurrent(
        _nextIndex,
        next: next,
        path: _nextPath!,
        duration: _nextDuration,
        volume: _incomingVolume,
        nextRate: plan.rate,
        position: audiblePosition,
        status: plan.beatMatched
            ? AutoMixStatus.mixing
            : AutoMixStatus.crossfading,
      );
      // The plan, fadeDuration and the phase lock's beat are song time; the
      // effect handover below is a short clock-time crossfade between two
      // aligned decks.
      final clock = autoMixStopwatch()..start();
      final songClock = _SongClock();
      final transition = plan;
      final phaseLock = plan.beatMatched
          ? AutoMixPhaseLock(
              baseRate: plan.rate,
              period: plan.beatPeriod.inMicroseconds / 1e6 * plan.rate,
            )
          : null;
      _log.d(
        'AutoMix started (${plan.beatMatched ? 'beat matched' : 'crossfade'}, '
        'rate=${plan.rate.toStringAsFixed(3)}, '
        'assisted=${plan.assisted && outgoing != original}, '
        'fallback=${plan.fallbackReason?.name ?? 'none'})',
      );
      _fadeTimer = Timer.periodic(const Duration(milliseconds: 40), (_) {
        if (_writing || generation != _generation) return;
        _writing = true;
        _fadeWrite = () async {
          try {
            final elapsed = songClock.elapsed;
            final levels = autoMixEnvelope(
              elapsed,
              transition,
              fadeDuration: fadeDuration,
              limitSummedGain: playbackEqualizer.value.enabled,
            );
            final dry = _effectDry;
            final progress = (clock.elapsedMicroseconds / 240000).clamp(
              0.0,
              1.0,
            );
            final handover = progress * progress * (3 - 2 * progress);
            if (dry != null) {
              await dry.setVolume(
                outgoingVolume * levels.outgoing * (1 - handover),
              );
              if (generation != _generation) return;
            }
            if (_outgoing != null) {
              await outgoing.setVolume(
                outgoingVolume * levels.outgoing * (dry == null ? 1 : handover),
              );
            }
            if (generation != _generation) return;
            await incoming.setVolume(_incomingVolume * levels.incoming);
            if (generation != _generation) return;
            var targetRate = levels.rate;
            if (phaseLock != null &&
                elapsed < fadeDuration &&
                _outgoing != null) {
              targetRate = phaseLock.rateAt(elapsed);
              if (phaseLock.shouldMeasure(elapsed)) {
                final error = await _phaseError(
                  incoming,
                  outgoing,
                  transition,
                  outgoingOffset: outgoing == original
                      ? Duration.zero
                      : transition.start,
                );
                if (generation != _generation) return;
                phaseLock.observe(elapsed, error);
                targetRate = phaseLock.rateAt(elapsed);
                if (!phaseLock.trusted) {
                  _setStatus(AutoMixStatus.crossfading);
                  _log.w(
                    'AutoMix phase tracking lost reliable positions; keeping the fade without further corrections',
                  );
                }
              }
            }
            if ((targetRate - rate).abs() > 0.001 || levels.complete) {
              await incoming.setPlaybackRate(targetRate);
              rate = targetRate;
            }
            if (generation != _generation) return;
            if (dry != null && progress >= 1) {
              _effectDry = null;
              await handler._disposeDeck(dry);
              if (generation != _generation) return;
            }
            if (elapsed >= fadeDuration && _outgoing != null) {
              _outgoing = null;
              await handler._disposeDeck(outgoing);
              final tail = _effectTail;
              _effectTail = null;
              await tail?.dispose();
              _setStatus(AutoMixStatus.idle);
            }
            if (levels.complete) {
              _fadeTimer?.cancel();
              _fadeTimer = null;
              rate = 1;
              _mixPins.clear();
              await handler._cleanupPendingResolvedPaths();
              handler._broadcastState();
            }
          } catch (error) {
            _log.w('AutoMix transition ended early: $error');
            // Defer cancellation until this volume write has unwound.
            scheduleMicrotask(() => unawaited(cancel()));
          } finally {
            _writing = false;
          }
        }();
      });
    } catch (error) {
      _log.w('AutoMix start skipped: $error');
      if (generation == _generation) await _abandonStart(generation);
    } finally {
      if (generation == _generation) _starting = false;
    }
  }

  Future<void> _abandonStart(int generation) async {
    final attempt = _attempt;
    await cancel();
    // Do not repeatedly prepare the same stalled transition on every tick.
    if (_generation == generation + 1) _attempt = attempt;
  }

  /// Keeps the silent effect deck within [tolerance] of the live song. Two
  /// players cannot share a clock, so a corrected seek is checked again.
  Future<bool> _alignEffect(
    PlaybackDeck effect,
    PlaybackDeck live,
    AutoMixPlan plan,
    int generation, {
    Duration tolerance = const Duration(milliseconds: 50),
  }) async {
    for (var attempt = 0; attempt < 3; attempt++) {
      final readClock = autoMixStopwatch()..start();
      final effectPosition = await effect.getCurrentPosition();
      final livePosition = await live.getCurrentPosition();
      if (!_current(generation)) return false;
      if (effectPosition == null || livePosition == null) return false;
      // Both decoders keep playing while their native position replies are
      // in flight. Close readings can still refer to different instants.
      final uncertainty = _songTime(readClock.elapsed);
      if (uncertainty >= tolerance) return false;
      final target = livePosition - plan.start;
      if (target.isNegative) return false;
      if ((target - effectPosition).abs() + uncertainty <= tolerance) {
        return true;
      }
      await effect.seek(target);
      if (!_current(generation)) return false;
      if (await _waitForProgress(effect, target, generation) == null) {
        return false;
      }
    }
    return false;
  }

  /// Puts the silent incoming deck on the outgoing song's beat grid. It was
  /// cued on its first beat, but the start timer, platform calls and decoder
  /// startup delay it by an unknown amount, and at 150 BPM 100 ms is already
  /// a quarter beat. A seek takes time as well, so each retry leads the target
  /// by the lag the previous seek left behind. Returns null when the deck
  /// stops advancing or the transition is no longer current.
  Future<({Duration position, bool aligned})?> _alignIncoming(
    PlaybackDeck incoming,
    PlaybackDeck outgoing,
    AutoMixPlan plan,
    Duration position,
    int generation, {
    Duration tolerance = const Duration(milliseconds: 20),
  }) async {
    var current = position;
    var lead = Duration.zero;
    // Per try: the error, how long the three reads took and the seek's wait.
    final errors = <int>[], reads = <int>[], seeks = <int>[];
    String trace() =>
        'tries=${errors.join('/')}ms, reads=${reads.join('/')}ms, '
        'seeks=${seeks.join('/')}ms, '
        'engines=${_engineName(outgoing)}->${_engineName(incoming)}';
    for (var attempt = 0; attempt <= 3; attempt++) {
      final before = await outgoing.getCurrentPosition();
      final incomingPosition = await incoming.getCurrentPosition();
      final after = await outgoing.getCurrentPosition();
      if (!_current(generation)) return null;
      if (before == null || incomingPosition == null || after == null) {
        _log.w('AutoMix alignment got no position (${trace()})');
        return (position: current, aligned: false);
      }
      reads.add((after - before).inMilliseconds);
      if (after < before ||
          after - before > _songTime(const Duration(milliseconds: 80))) {
        _log.w('AutoMix alignment reads were too slow (${trace()})');
        return (position: incomingPosition, aligned: false);
      }
      // The incoming reading falls between the two outgoing readings.
      final elapsed = (before + after) ~/ 2 - plan.start;
      final target = plan.incomingStart + elapsed * plan.rate;
      final error = target - incomingPosition;
      errors.add(error.inMilliseconds);
      if (error.abs() <= tolerance) {
        _log.d(
          'AutoMix alignment verified: error=${error.inMilliseconds}ms '
          '(${trace()})',
        );
        return (position: incomingPosition, aligned: true);
      }
      if (attempt == 3) {
        _log.w(
          'AutoMix alignment exceeded tolerance: '
          'error=${error.inMilliseconds}ms (${trace()})',
        );
        return (position: incomingPosition, aligned: false);
      }
      // The first error is startup delay; later ones are what a seek lost.
      if (attempt > 0) lead += error;
      var destination = target + lead;
      if (destination.isNegative) destination = Duration.zero;
      final seekClock = autoMixStopwatch()..start();
      await incoming.seek(destination);
      if (!_current(generation)) return null;
      final progressed = await _waitForProgress(
        incoming,
        destination,
        generation,
      );
      if (progressed == null) return null;
      seeks.add(seekClock.elapsedMilliseconds);
      current = progressed;
    }
    return (position: current, aligned: false);
  }

  Future<double?> _phaseError(
    PlaybackDeck incoming,
    PlaybackDeck outgoing,
    AutoMixPlan plan, {
    Duration outgoingOffset = Duration.zero,
  }) async {
    try {
      final before = await outgoing.getCurrentPosition();
      final next = await incoming.getCurrentPosition();
      final after = await outgoing.getCurrentPosition();
      if (before == null ||
          next == null ||
          after == null ||
          after < before ||
          after - before > _songTime(const Duration(milliseconds: 80))) {
        return null;
      }
      final expected =
          plan.incomingStart +
          ((before + after) ~/ 2 + outgoingOffset - plan.start) * plan.rate;
      return (next - expected).inMicroseconds / 1e6;
    } catch (_) {
      // A missing position report must not interrupt either audible deck.
      return null;
    }
  }

  Future<Duration?> _waitForProgress(
    PlaybackDeck deck,
    Duration initialPosition,
    int generation,
  ) async {
    final clock = autoMixStopwatch()..start();
    while (_current(generation) && clock.elapsed < const Duration(seconds: 2)) {
      final position = await deck.getCurrentPosition();
      if (position != null &&
          position - initialPosition >= const Duration(milliseconds: 20)) {
        return position;
      }
      await Future<void>.delayed(const Duration(milliseconds: 40));
    }
    return null;
  }

  Future<void> cancel() async {
    _generation++;
    _cancelling++;
    analyzer.cancel();
    renderer.cancel();
    // Before the first wait: a seek or a skip follows at once.
    final native = _nativeDeck;
    final queued = _queuedMix != null;
    final mixing = native != null && _fadeTimer != null;
    _nativeDeck = null;
    _queuedMix = null;
    _effects = null;
    Future<void>? unqueued;
    if (queued) unqueued = native?.clearNextSource();
    if (mixing) native.mixer?.finishMix();
    _setStatus(AutoMixStatus.idle);
    _startTimer?.cancel();
    _startTimer = null;
    _fadeTimer?.cancel();
    _fadeTimer = null;
    final prepared = _prepared;
    final outgoing = _outgoing;
    final effectDry = _effectDry;
    final effectPrepared = _effectPrepared;
    final effectTail = _effectTail;
    final restore = outgoing != null || rate != 1;
    _prepared = null;
    _outgoing = null;
    _effectDry = null;
    _effectPrepared = null;
    _effectTail = null;
    _plan = null;
    _next = null;
    _nextPath = null;
    _nextDuration = null;
    _setPreparing(false);
    _starting = false;
    _attempt = null;
    try {
      await unqueued;
      await _fadeWrite;
      if (prepared != null) await handler._disposeDeck(prepared);
      if (outgoing != null) await handler._disposeDeck(outgoing);
      if (effectDry != null) await handler._disposeDeck(effectDry);
      if (effectPrepared != null) await handler._disposeDeck(effectPrepared);
      await effectTail?.dispose();
      if (restore && !handler._disposed) {
        await handler._player.setPlaybackRate(1);
        await handler._player.setVolume(handler._normalizationVolume);
      }
      rate = 1;
      _mixPins.clear();
      await handler._cleanupPendingResolvedPaths();
    } catch (error) {
      _log.w('AutoMix cleanup: $error');
    } finally {
      _cancelling--;
    }
  }

  Future<void> dispose() async {
    await cancel();
    analyzer.dispose();
    renderer.dispose();
  }
}
