part of 'music_player_service.dart';

/// Creates the clocks that time AutoMix fades and the position ticks that
/// feed them. Only tests replace it, to run transitions on a fake clock.
Stopwatch Function() autoMixStopwatch = Stopwatch.new;

// Plans, positions and leads are song time, which passes [playbackSpeed]
// times faster than the clock that times fades and waits. AutoMix and
// gapless playback run only on decks that apply the speed.

/// Song time that passes in [clock].
Duration _songTime(Duration clock) => clock * playbackSpeed.value;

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

/// Owns only the transition work: it plans a mix and hands it to the engine of
/// the player, the sole transport.
class _MusicAutoMix {
  _MusicAutoMix(this.handler, this.analyzer);

  /// How long before the end of a song its mix is prepared. A plan starts
  /// within the last minute (the longest fade), which leaves preparation
  /// at least 90 s, and a song skipped earlier prepares nothing. Song time
  /// at normal speed; it grows with a faster speed ([_songLead]).
  static const lead = Duration(seconds: 150);

  final MusicPlayerHandler handler;
  final AutoMixAnalyzer analyzer;
  final _preparationPins = <int, Set<String>>{};
  final _mixPins = <String>{};
  PlayableMedia? _next;
  String? _attempt;
  int _queueRevision = -1;
  int _playGeneration = -1;
  int _generation = 0;
  int _cancelling = 0;
  bool _preparing = false;

  /// The deck whose engine holds a planned or running mix of its own.
  ClipPlaybackDeck? _nativeDeck;
  DeckMix? _queuedMix;

  /// The live effect graph still to install, and where the plan wants it.
  ({String filters, Duration at})? _effects;

  /// How long before the mix its live effects go in: past the audio the
  /// engine has decoded ahead.
  static const _effectLead = Duration(seconds: 2);

  /// The incoming song's rate, relative to [playbackSpeed]: 1 plays at the
  /// listener's speed (every deck multiplies its rate by it).
  double rate = 1;
  Timer? _fadeTimer;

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

  Set<String> get pinnedPaths => {
    ..._mixPins,
    for (final paths in _preparationPins.values) ...paths,
  };

  bool get _canMix =>
      !handler._cast.active &&
      handler._settings.autoMix &&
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
    if (!_canMix || _cancelling > 0 || _fadeTimer != null) return false;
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
    if (!_canMix || _cancelling > 0 || _fadeTimer != null) return;
    // Decided before any analysis, so the analyzer never starts for this
    // boundary.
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
    try {
      if (nextIndex < 0 || nextIndex == index || index < 0) return;
      final current = handler._media[index];
      final next = handler._media[nextIndex];
      if (current.isNetwork || next.isNetwork) return;
      if (isCueVirtualPath(next.source)) return;
      // Only songs mix: a station has no end, and an episode or audiobook
      // file is heard to its last word.
      if (!current.kind.isSong || !next.kind.isSong) return;
      // A mix plays both songs at one speed and pitch; a song keeping
      // another starts on its own after the ordinary transition.
      if (!handler._sameTempo(current, next)) return;
      final currentPath = await handler._resolveSource(current);
      if (currentPath == null || !_current(generation)) return;
      pins.add(currentPath);
      final nextPath = await handler._resolveSource(next);
      if (nextPath == null || !_current(generation)) return;
      // A song a paired phone is still sending (or sending again, its
      // received copy gone) streams from a URL, which neither the mix nor
      // the analysis opens.
      if (_isUrl(currentPath) || _isUrl(nextPath)) return;
      pins.add(nextPath);
      final player = handler._player;
      // Only an engine with a mixer of its own mixes. Cast has none and plays
      // one song after the other.
      if (player is! ClipPlaybackDeck || player.mixer == null) return;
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
    } catch (error) {
      _log.w('AutoMix preparation skipped: $error');
    } finally {
      _preparationPins.remove(generation);
      if (generation == _generation) _setPreparing(false);
      await handler._cleanupPendingResolvedPaths();
    }
  }

  /// Plans the mix and hands it to the engine, which starts it by itself.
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

  Future<void> cancel() async {
    _generation++;
    _cancelling++;
    analyzer.cancel();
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
    _fadeTimer?.cancel();
    _fadeTimer = null;
    final restore = rate != 1;
    _next = null;
    _setPreparing(false);
    _attempt = null;
    try {
      await unqueued;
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
  }
}
