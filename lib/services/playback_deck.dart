import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/foundation.dart';
import 'package:mornye/models/settings.dart';

/// Transport state reported by a [PlaybackDeck].
enum PlaybackDeckState { stopped, playing, paused, completed, disposed }

/// In-app PCM gain when fine player volume is enabled.
/// Mixed decks multiply their own gain (normalization and fades) by this value.
final playbackOutputVolume = ValueNotifier<double>(1);

/// [playbackOutputVolume] as a stream: the current value, then each change.
Stream<double> playbackOutputVolumeChanges() =>
    Stream<double>.multi((listener) {
      void changed() => listener.add(playbackOutputVolume.value);
      playbackOutputVolume.addListener(changed);
      changed();
      listener.onCancel = () => playbackOutputVolume.removeListener(changed);
    });

/// Android: the beta `media3Engine` setting, off by default. While it is on,
/// the music player and AutoMix decks play through media3
/// (`Media3EngineDeck`), except sources for the native USB and AAudio
/// outputs, which stay on audioplayers. A change applies from the next song.
final playbackMedia3Engine = ValueNotifier<bool>(false);

/// Android: every deck plays through the FFaudio engine
/// (`FFaudioPlaybackDeck`) instead of audioplayers and media3. On unless built
/// with `--dart-define=FFAUDIO_ENGINE=false`; decks read it as they are made.
final playbackFFaudioEngine = ValueNotifier<bool>(
  const bool.fromEnvironment('FFAUDIO_ENGINE', defaultValue: true),
);

/// The settings as they apply to the chosen engine. The FFaudio engine has no
/// USB, DoP or DAP output, so those count as off; nothing is saved.
AppSettings settingsInForce(AppSettings settings) => playbackFFaudioEngine.value
    ? settings.copyWith(
        usbBitPerfect: false,
        usbDirect: false,
        usbDsdOverPcm: false,
        usbAllowFixedVolume: false,
        usbDitherHighPass: false,
        dapExclusive: false,
      )
    : settings;

/// Android: the `skipSilence` setting while [playbackMedia3Engine] is on and
/// AutoMix is off. media3 decks jump over silent passages while it is true;
/// audioplayers decks ignore it.
final playbackSkipSilence = ValueNotifier<bool>(false);

/// The `playbackSpeed` setting. Every deck multiplies the rate it is given
/// ([PlaybackDeck.setPlaybackRate], 1 unless AutoMix is beat matching) by
/// this value, and applies a change at once, also mid-song.
final playbackSpeed = ValueNotifier<double>(1);

/// Pitch for every song, from the `playbackKeepPitch` and `playbackPitch`
/// settings.
@immutable
class PlaybackPitch {
  const PlaybackPitch({this.semitones = 0, this.followsRate = false});

  /// No shift; the pitch stays put while the speed changes.
  static const none = PlaybackPitch();

  /// Shift on top of [followsRate], from -12 to 12.
  final double semitones;

  /// True lets the pitch follow the deck's effective rate (a record played
  /// faster or slower); false keeps it while the speed changes.
  final bool followsRate;

  /// Frequency factor for a deck playing at [rate] (its effective rate,
  /// [playbackSpeed] included).
  double factorAt(double rate) =>
      math.pow(2, semitones / 12).toDouble() * (followsRate ? rate : 1);

  @override
  bool operator ==(Object other) =>
      other is PlaybackPitch &&
      other.semitones == semitones &&
      other.followsRate == followsRate;

  @override
  int get hashCode => Object.hash(semitones, followsRate);
}

/// Applied by every deck that can change pitch, at once, also mid-song.
final playbackPitch = ValueNotifier<PlaybackPitch>(PlaybackPitch.none);

/// What the output playing now can do with [playbackSpeed] and
/// [playbackPitch]. The music player keeps it current for the deck that
/// plays; the speed and pitch controls read it.
enum PlaybackTempoSupport {
  /// Speed, keeping or following pitch, and the pitch shift.
  full,

  /// Speed only (pitch kept); the pitch controls do nothing on this output.
  speedOnly,

  /// Neither: the audio does not pass through the app (Cast, Android USB
  /// bit-perfect or direct output).
  none,
}

final playbackTempoSupport = ValueNotifier<PlaybackTempoSupport>(
  PlaybackTempoSupport.full,
);

/// Counts changes of a deck's [PlaybackDeck.tempoSupport] that no call to
/// the deck caused (an engine refusing a pitch shift for its source), so
/// the music player publishes [playbackTempoSupport] again.
final playbackTempoSupportRevision = ValueNotifier<int>(0);

/// Called by a deck whose [PlaybackDeck.tempoSupport] changed by itself.
void notifyPlaybackTempoSupportChanged() =>
    playbackTempoSupportRevision.value++;

/// The `spatialAudio` setting. True lets the platform spatialize songs (its
/// default on Android); false asks it never to. media3 decks and the
/// audioplayers forks apply it.
final playbackSpatialAudio = ValueNotifier<bool>(true);

/// A deck that can append a source to its existing output without opening a
/// second device. The start callback replaces the ordinary completion handoff.
abstract interface class QueuedPlaybackDeck implements PlaybackDeck {
  bool get canQueueNextSource;
  Future<bool> queueNextSource(
    String source, {
    required double volume,
    required void Function() onStarted,
  });
  Future<void> clearNextSource();
}

/// How the next song follows the playing one on a [MixingPlaybackDeck].
/// Positions and lengths are times of the files.
@immutable
class DeckMix {
  const DeckMix({
    required this.start,
    required this.volume,
    this.duration = Duration.zero,
    this.incomingStart = Duration.zero,
    this.rate = 1,
    this.limitSum = false,
  });

  /// Where in the playing song the next one comes in.
  final Duration start;

  /// The crossfade, in time of the playing song, which ends where it does;
  /// zero joins the two without a gap. [start] plus this is the playing
  /// song's end, and both zero leave it its whole file.
  final Duration duration;

  /// Where the next song begins.
  final Duration incomingStart;

  /// The next song's tempo, on top of [playbackSpeed].
  final double rate;

  /// The next song's gain, as [PlaybackDeck.setVolume] takes it.
  final double volume;

  /// Keeps the two gains of a crossfade together at 1 or below.
  final bool limitSum;

  Duration get end => start + duration;
}

/// A deck whose engine mixes the queued song in itself, at an exact position
/// and on its own clock.
abstract interface class MixingPlaybackDeck implements QueuedPlaybackDeck {
  /// The length of [source]; throws when it can not be opened.
  Future<Duration?> probeDuration(String source);

  /// Queues [source] to follow as [mix] says; [onStarted] is called when it
  /// becomes audible. [clearNextSource] takes it back, unless it is audible by
  /// then or becomes so before the engine gets to it: [onStarted] is called
  /// all the same.
  Future<bool> queueMix(
    String source,
    DeckMix mix, {
    required void Function() onStarted,
  });

  /// An FFmpeg filter graph over the playing song while a mix is queued; it
  /// leaves with that song, or with the mix when that is taken back.
  void setOutgoingFilters(String filters);

  /// The playing song's own tempo, on top of [setPlaybackRate].
  void setMixRate(double rate);

  /// Ends a crossfade now and drops the playing song's own tempo.
  void finishMix();

  /// Reports a queued song the engine already plays at once, not with the
  /// engine's next events.
  void catchUp();
}

/// One audio player owned by the music runtime. The main player and each
/// AutoMix deck are separate instances created through
/// `PlaybackDependencies.createDeck`.
///
/// Every implementation also:
/// - applies `playbackEqualizer` (`playback_equalizer.dart`) to its own output
///   and reports failures with `reportEqualizerError`, keyed by player id;
/// - multiplies [setVolume] by [playbackOutputVolume];
/// - multiplies [setPlaybackRate] by [playbackSpeed] and applies
///   [playbackPitch] at that effective rate, as far as [tempoSupport] says,
///   at once on every change, also mid-song and while paused (without
///   starting playback), and to every later source;
/// - delivers runtime failures as errors on [onPlayerStateChanged], and makes
///   [resume] throw when the current source failed to load.
abstract interface class PlaybackDeck {
  PlaybackDeckState get state;

  /// True while a native output bypasses the mixer (Android USB bit-perfect).
  /// Volume, rate and the equalizer have no effect in that mode.
  bool get isDirect;

  /// What this deck does with [playbackSpeed] and [playbackPitch] for the
  /// source it holds now. A change the deck notices by itself also calls
  /// [notifyPlaybackTempoSupportChanged].
  PlaybackTempoSupport get tempoSupport;

  /// True when a direct output lost its route and the source must be loaded
  /// again before playback can continue.
  bool get needsSourceReload;

  Stream<PlaybackDeckState> get onPlayerStateChanged;
  Stream<Duration> get onDurationChanged;
  Stream<Duration> get onPositionChanged;
  Stream<void> get onPlayerComplete;

  /// Emits [onPositionChanged] every [interval] while playing. Updates must
  /// not depend on rendered frames: AutoMix runs with the display asleep.
  /// A tick [wanted] answers false for is skipped without asking the engine.
  void startPositionUpdates(Duration interval, {bool Function()? wanted});

  /// Applies the platform's music output configuration (audio focus, usage,
  /// keeping the source after completion). Called before each new source.
  Future<void> configureOutput();

  /// Linear gain from 0 to 1, before [playbackOutputVolume].
  Future<void> setVolume(double volume);
  Future<void> setPlaybackRate(double rate);

  /// Loads [url]. [arriving] marks a file still being written behind it (a
  /// song a paired phone is sending), which must start before it is whole.
  Future<void> setNetworkSource(String url, {bool arriving = false});

  /// Loads a local file. The output flags request Android's native USB and
  /// exclusive paths; other decks ignore them, except that [requiresDsd]
  /// throws when the deck cannot play DSD. [usbMaxSampleRate] above zero is
  /// the highest rate the direct USB driver may set on the DAC, and
  /// [usbDitherHighPass] picks high-pass dither for a song it converts.
  Future<void> setFileSource(
    String path, {
    bool preferBitPerfect = false,
    bool directUsb = false,
    bool allowDop = false,
    bool requiresDsd = false,
    bool allowFixedVolume = false,
    bool dapExclusive = false,
    int usbMaxSampleRate = 0,
    bool usbDitherHighPass = false,
  });

  /// Abandons a source that is still preparing, if any.
  Future<void> cancelPreparation();

  Future<void> resume();
  Future<void> pause();
  Future<void> seek(Duration position);
  Future<void> stop();

  /// Has the engine start [next], a paused deck holding a loaded source, the
  /// moment this deck's source ends, so the two songs join without a gap.
  /// [resume] on [next] afterwards only confirms the state. Returns false
  /// when the engine cannot chain these decks; [next] then waits for
  /// [resume]. Null unlinks a deck set earlier.
  Future<bool> setNextDeck(PlaybackDeck? next);

  Future<Duration?> getCurrentPosition();
  Future<Duration?> getDuration();

  /// Releases the native player. The deck is unusable afterwards.
  Future<void> dispose();
}
