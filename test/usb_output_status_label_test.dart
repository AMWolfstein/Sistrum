import 'package:flutter/widgets.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mornye/l10n/app_localizations.dart';
import 'package:mornye/l10n/app_localizations_en.dart';
import 'package:mornye/services/music_playback_deck.dart';
import 'package:mornye/utils/usb_output_status_label.dart';

const _bitPerfectFallback = {
  'en':
      'This device or audio format does not support bit-perfect output. '
      'Using normal playback.',
  'fr':
      'Cet appareil ou ce format audio ne prend pas en charge la sortie '
      '« bit-perfect ». Lecture normale.',
};

void main() {
  for (final language in ['en', 'fr']) {
    test('USB states remain distinct in $language', () async {
      final l10n = await AppLocalizations.delegate.load(Locale(language));
      expect(l10n.localeName, language);
      final labels = [
        for (final reason in [
          'idle',
          'preparing',
          'ready',
          'cancelled',
          'unsupported',
          'format_unsupported',
          'dac_format_rejected',
          'dac_unsupported',
          'dac_open_failed',
          'timeout',
          'decode_failed',
          'android_version',
          'permission_denied',
          'permission_declined',
        ])
          usbOutputStatusLabel(l10n, UsbAudioStatus(reason: reason)),
      ];
      expect(labels.toSet(), hasLength(14));
      expect(
        usbOutputStatusLabel(l10n, const UsbAudioStatus(reason: 'active')),
        _bitPerfectFallback[language],
      );
    });

    test(
      'missing French status copy falls back to English in $language',
      () async {
        final l10n = await AppLocalizations.delegate.load(Locale(language));
        const expected = {
          'ready': 'USB output is ready. Start playback to activate it.',
          'preparing': 'Preparing USB audio output...',
          'cancelled':
              'USB preparation was cancelled. Select a track to try again.',
          'permission_declined':
              'USB access was declined. Turn the Direct USB driver off and on, '
              'or plug the DAC in again, to be asked again. '
              'Using normal playback.',
          'format_unsupported':
              "This song's format cannot be sent directly to the DAC yet. "
              'Using normal playback.',
          'decoder_unavailable':
              "This song's format cannot be sent directly to the DAC yet. "
              'Using normal playback.',
          'dac_format_rejected':
              "The DAC refused this song's format. Using normal playback.",
          'dac_unsupported':
              'This DAC does not work with the direct USB driver yet. '
              'Using normal playback.',
          'dac_open_failed':
              'Could not open the DAC. Another app may be using it. '
              'Using normal playback.',
          'timeout':
              'The song took too long to start on the DAC. Using normal playback.',
          'decode_failed':
              'This song stopped decoding during direct playback. Playback '
              'paused; select a track to continue.',
          'android_version':
              'Bit-perfect USB output needs Android 14 or later. Try the direct '
              'USB driver. Using normal playback.',
        };
        for (final MapEntry(:key, :value) in expected.entries) {
          expect(
            usbOutputStatusLabel(l10n, UsbAudioStatus(reason: key)),
            value,
            reason: '$key ($language)',
          );
        }
      },
    );

    test('failure labels name the format in $language', () async {
      final l10n = await AppLocalizations.delegate.load(Locale(language));
      String label(UsbAudioStatus status) => usbOutputStatusLabel(l10n, status);
      expect(
        label(
          const UsbAudioStatus(
            reason: 'format_unsupported',
            codec: 'ALAC',
            sourceBitDepth: 32,
          ),
        ),
        "This song's format (ALAC 32-bit) cannot be sent directly to the DAC "
        'yet. Using normal playback.',
      );
      // A lossy codec has no depth of its own to name.
      expect(
        label(
          const UsbAudioStatus(
            reason: 'format_unsupported',
            codec: 'AC-3',
            lossy: true,
            sourceBitDepth: 16,
          ),
        ),
        "This song's format (AC-3) cannot be sent directly to the DAC yet. "
        'Using normal playback.',
      );
      expect(
        label(
          const UsbAudioStatus(reason: 'decoder_unavailable', codec: 'ALAC'),
        ),
        'This phone has no ALAC decoder for direct DAC output. '
        'Using normal playback.',
      );
      expect(
        label(const UsbAudioStatus(reason: 'decoder_unavailable')),
        "This song's format cannot be sent directly to the DAC yet. "
        'Using normal playback.',
      );
      expect(
        label(
          const UsbAudioStatus(reason: 'channels_unsupported', channels: 6),
        ),
        'This song has 6 channels. Direct DAC output plays mono and stereo '
        'only. Using normal playback.',
      );
      expect(
        label(const UsbAudioStatus(reason: 'channels_unsupported')),
        _bitPerfectFallback[language],
      );
      expect(
        label(
          const UsbAudioStatus(
            reason: 'dac_format_rejected',
            bitDepth: 32,
            sampleRate: 384000,
            channels: 2,
          ),
        ),
        'The DAC refused 32-bit 384 kHz. Using normal playback.',
      );
      expect(
        label(
          const UsbAudioStatus(
            reason: 'dac_format_rejected',
            sourceBitDepth: 16,
            sampleRate: 44100,
            channels: 1,
          ),
        ),
        'The DAC refused mono 16-bit 44.1 kHz. Using normal playback.',
      );
    });

    test(
      'an active lossy source is not shown as lossless in $language',
      () async {
        final l10n = await AppLocalizations.delegate.load(Locale(language));
        const lossless = UsbAudioStatus(
          reason: 'active',
          device: 'DAC',
          sampleRate: 44100,
          bitDepth: 24,
          codec: 'ALAC',
        );
        const lossy = UsbAudioStatus(
          reason: 'active',
          device: 'DAC',
          sampleRate: 44100,
          bitDepth: 24,
          codec: 'AAC',
          lossy: true,
        );
        expect(
          usbOutputStatusLabel(l10n, lossless),
          'DAC · 24-bit PCM · 44.1 kHz',
        );
        expect(
          usbOutputStatusLabel(l10n, lossy),
          'DAC · AAC, lossy source · 24-bit PCM · 44.1 kHz',
        );
        // A rate the DAC refused is named with the rate it plays instead.
        expect(
          usbOutputStatusLabel(
            l10n,
            const UsbAudioStatus(
              reason: 'active',
              device: 'DAC',
              sampleRate: 96000,
              bitDepth: 24,
              outputSampleRate: 48000,
            ),
          ),
          'DAC · 24-bit PCM · 96.0 kHz, resampled to 48.0 kHz',
        );
      },
    );
  }

  test('every USB status uses the supplied localization', () {
    final l10n = _FixtureLocalizations();
    String label(UsbAudioStatus status) => usbOutputStatusLabel(l10n, status);

    expect(label(const UsbAudioStatus(reason: 'ready')), 'fixture-ready');
    expect(
      label(const UsbAudioStatus(reason: 'preparing')),
      'fixture-preparing',
    );
    expect(
      label(const UsbAudioStatus(reason: 'cancelled')),
      'fixture-cancelled',
    );
    expect(
      label(const UsbAudioStatus(reason: 'dsd_unsupported')),
      'fixture-dsd',
    );
    expect(
      label(const UsbAudioStatus(reason: 'volume_unavailable')),
      'fixture-volume',
    );
    expect(
      label(const UsbAudioStatus(reason: 'exclusive_unavailable')),
      'fixture-exclusive',
    );
    expect(
      label(const UsbAudioStatus(reason: 'permission_denied')),
      'fixture-permission-denied',
    );
    expect(
      label(const UsbAudioStatus(reason: 'permission_declined')),
      'fixture-permission-declined',
    );
    expect(label(const UsbAudioStatus(reason: 'no_usb')), 'fixture-no-usb');
    expect(
      label(const UsbAudioStatus(reason: 'route_changed')),
      'fixture-route-changed',
    );
    expect(label(const UsbAudioStatus(reason: 'idle')), 'fixture-idle');
    expect(
      label(
        const UsbAudioStatus(
          reason: 'format_unsupported',
          codec: 'ALAC',
          sourceBitDepth: 32,
        ),
      ),
      'fixture-format(ALAC 32-bit)',
    );
    expect(
      label(
        const UsbAudioStatus(
          reason: 'format_unsupported',
          codec: 'AC-3',
          lossy: true,
          sourceBitDepth: 16,
        ),
      ),
      'fixture-format(AC-3)',
    );
    expect(
      label(const UsbAudioStatus(reason: 'format_unsupported')),
      'fixture-format-generic',
    );
    expect(
      label(const UsbAudioStatus(reason: 'decoder_unavailable', codec: 'ALAC')),
      'fixture-decoder(ALAC)',
    );
    expect(
      label(const UsbAudioStatus(reason: 'decoder_unavailable')),
      'fixture-format-generic',
    );
    expect(
      label(const UsbAudioStatus(reason: 'channels_unsupported', channels: 6)),
      'fixture-channels(6)',
    );
    expect(
      label(const UsbAudioStatus(reason: 'channels_unsupported')),
      'fixture-bit-perfect-fallback',
    );
    expect(
      label(
        const UsbAudioStatus(
          reason: 'dac_format_rejected',
          bitDepth: 32,
          sampleRate: 384000,
          channels: 2,
        ),
      ),
      'fixture-rejected(32-bit 384 kHz)',
    );
    expect(
      label(
        const UsbAudioStatus(
          reason: 'dac_format_rejected',
          sourceBitDepth: 16,
          sampleRate: 44100,
          channels: 1,
        ),
      ),
      'fixture-rejected(mono 16-bit 44.1 kHz)',
    );
    expect(
      label(const UsbAudioStatus(reason: 'dac_format_rejected')),
      'fixture-rejected-generic',
    );
    expect(
      label(const UsbAudioStatus(reason: 'dac_unsupported')),
      'fixture-dac-unsupported',
    );
    expect(
      label(const UsbAudioStatus(reason: 'dac_open_failed')),
      'fixture-dac-open',
    );
    expect(label(const UsbAudioStatus(reason: 'timeout')), 'fixture-timeout');
    expect(
      label(const UsbAudioStatus(reason: 'decode_failed')),
      'fixture-decode',
    );
    expect(
      label(const UsbAudioStatus(reason: 'android_version')),
      'fixture-android',
    );
    expect(
      label(const UsbAudioStatus(reason: 'unknown')),
      'fixture-bit-perfect-fallback',
    );
    expect(
      label(
        const UsbAudioStatus(
          reason: 'active',
          device: 'DAC',
          sampleRate: 44100,
          bitDepth: 24,
          codec: 'AAC',
          lossy: true,
        ),
      ),
      'DAC · fixture-lossy(AAC) · 24-bit PCM · 44.1 kHz',
    );
    expect(
      label(
        const UsbAudioStatus(
          reason: 'active',
          device: 'DAC',
          sampleRate: 96000,
          bitDepth: 24,
          outputSampleRate: 48000,
        ),
      ),
      'DAC · 24-bit PCM · fixture-resampled(96.0 kHz|48.0 kHz)',
    );
  });
}

class _FixtureLocalizations extends AppLocalizationsEn {
  @override
  String get usbOutputReady => 'fixture-ready';

  @override
  String get usbOutputPreparing => 'fixture-preparing';

  @override
  String get usbOutputCancelled => 'fixture-cancelled';

  @override
  String get usbDsdUnsupported => 'fixture-dsd';

  @override
  String get usbVolumeUnavailable => 'fixture-volume';

  @override
  String get dapExclusiveUnavailable => 'fixture-exclusive';

  @override
  String get usbPermissionDenied => 'fixture-permission-denied';

  @override
  String get usbPermissionDeclined => 'fixture-permission-declined';

  @override
  String get usbBitPerfectNoDevice => 'fixture-no-usb';

  @override
  String get usbBitPerfectRouteChanged => 'fixture-route-changed';

  @override
  String get usbBitPerfectPending => 'fixture-idle';

  @override
  String usbFormatUnsupported(String format) => 'fixture-format($format)';

  @override
  String get usbFormatUnsupportedGeneric => 'fixture-format-generic';

  @override
  String usbDecoderUnavailable(String codec) => 'fixture-decoder($codec)';

  @override
  String usbChannelsUnsupported(int channels) => 'fixture-channels($channels)';

  @override
  String usbDacFormatRejected(String format) => 'fixture-rejected($format)';

  @override
  String get usbDacFormatRejectedGeneric => 'fixture-rejected-generic';

  @override
  String get usbDacUnsupported => 'fixture-dac-unsupported';

  @override
  String get usbDacOpenFailed => 'fixture-dac-open';

  @override
  String get usbPrepareTimeout => 'fixture-timeout';

  @override
  String get usbDecodeFailed => 'fixture-decode';

  @override
  String get usbAndroidVersion => 'fixture-android';

  @override
  String get usbBitPerfectFallback => 'fixture-bit-perfect-fallback';

  @override
  String usbOutputLossySource(String codec) => 'fixture-lossy($codec)';

  @override
  String usbOutputResampled(String rate, String output) =>
      'fixture-resampled($rate|$output)';
}
