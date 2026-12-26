package com.antonkarpenko.ffmpegkit.ffaudio;

import java.nio.charset.StandardCharsets;

/**
 * The native engine (FFaudio played through Oboe), one per process, as the device tests of this
 * module drive it. The app uses it from Dart (lib/ffaudio.dart). Methods returning int give 0 or a negative result code.
 */
public final class FFaudioEngine {
    /** Channel counts for {@link #init} besides 1..8: DEVICE_CHANNELS opens the current track's layout. */
    public static final int DEVICE_CHANNELS = 0;
    /** No device stream; {@link #renderOffline} takes the sample-exact mix. */
    public static final int OFFLINE = -1;

    public static final int EVENT_TRACK_STARTED = 4;
    public static final int EVENT_TRACK_ENDED = 5;
    public static final int END_FINISHED = 0;
    public static final int END_SKIPPED = 1;
    public static final int END_ERROR = 2;
    public static final int ERROR_TRUNCATED = -100;

    static {
        System.loadLibrary("mornye_engine");
    }

    private FFaudioEngine() {}

    public static final class Status {
        public final int handle;
        public final double position;
        public final double duration;
        public final boolean paused;
        public final int sampleRate;
        public final int channels;

        Status(double[] v) {
            handle = (int) v[0];
            position = v[1];
            duration = v[2];
            paused = v[3] != 0;
            sampleRate = (int) v[4];
            channels = (int) v[5];
        }
    }

    public static final class Event {
        public final int type;
        public final int handle;
        public final int reason;
        public final int error;

        Event(int[] v) {
            type = v[0];
            handle = v[1];
            reason = v[2];
            error = v[3];
        }
    }

    public static final class Output {
        public final boolean open;
        public final int sampleRate, channels, channelMask, framesPerBurst, bufferSize,
                bufferCapacity, audioApi, sharingMode, performanceMode, deviceId, underruns,
                latencyMs, reopenCount;
        public final long callbacks, frames, soundFrames;
        /** Missing frames: decoder behind, before the first audio or after a seek, network refill. */
        public final long shortfallFrames, startFrames, networkFrames;
        /** Oboe's spatialization behavior of the stream: 1 auto, 2 never, 0 not reported. */
        public final int spatial;

        Output(long[] v) {
            open = v[0] != 0;
            sampleRate = (int) v[1];
            channels = (int) v[2];
            channelMask = (int) v[3];
            framesPerBurst = (int) v[4];
            bufferSize = (int) v[5];
            bufferCapacity = (int) v[6];
            audioApi = (int) v[7];
            sharingMode = (int) v[8];
            performanceMode = (int) v[9];
            deviceId = (int) v[10];
            underruns = (int) v[11];
            latencyMs = (int) v[12];
            reopenCount = (int) v[13];
            callbacks = v[14];
            frames = v[15];
            soundFrames = v[16];
            shortfallFrames = v[17];
            startFrames = v[18];
            networkFrames = v[19];
            spatial = (int) v[20];
        }

        @Override
        public String toString() {
            return "rate=" + sampleRate + " channels=" + channels + " mask=" + channelMask
                    + " burst=" + framesPerBurst + " buffer=" + bufferSize + "/" + bufferCapacity
                    + " api=" + audioApi + " sharing=" + sharingMode + " performance="
                    + performanceMode + " device=" + deviceId + " underruns=" + underruns
                    + " latencyMs=" + latencyMs + " reopens=" + reopenCount + " callbacks="
                    + callbacks + " frames=" + frames + " soundFrames=" + soundFrames
                    + " shortfall=" + shortfallFrames + " start=" + startFrames
                    + " network=" + networkFrames;
        }
    }

    public static int init(int channels) {
        return nativeInit(channels);
    }

    /** Returns the track handle (> 0) or a negative result code. */
    public static int play(String path) {
        return nativePlay(path.getBytes(StandardCharsets.UTF_8));
    }

    public static int queue(String path) {
        return nativeQueue(path.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * The path of an open descriptor: a file, or a seekable proxy that can not be opened again by path.
     * The engine duplicates it in the call that takes the path, so the caller may close it right after.
     */
    public static String descriptorPath(int fd) {
        return "fdsource:" + fd;
    }

    /** The level of one current or queued track, 0..4; above 1 is a boost. */
    public static native int setTrackGain(int handle, float gain);

    /** See {@code me_set_equalizer()}. */
    public static int setEqualizer(double[] values) {
        return nativeSetEqualizer(values);
    }

    /** 0.25..4; without {@code keepPitch} the pitch follows the rate. */
    public static native int setSpeed(double factor, boolean keepPitch);

    /** A pitch factor, 0.5..2, on top of {@link #setSpeed}. */
    public static native int setPitch(double factor);

    public static native int setSkipSilence(boolean skip);

    /** Whether the system may spatialize the output. */
    public static native int setSpatial(boolean spatial);

    /** Queues a planned mix, see {@code me_queue_mix()}. */
    public static int queueMix(String path, double start, double fade, boolean limitSum) {
        return nativeQueueMix(path.getBytes(StandardCharsets.UTF_8), start, fade, limitSum);
    }

    /** Decodes the whole file beside playback; its frames, or a negative result code. */
    public static long decode(String path) {
        return nativeDecode(path.getBytes(StandardCharsets.UTF_8));
    }

    /** An FFmpeg audio filter graph over every track; "" removes it. */
    public static int setFilters(String filters) {
        return nativeSetFilters(filters.getBytes(StandardCharsets.UTF_8));
    }

    /** An FFmpeg audio filter graph over one current or queued track; "" removes it. */
    public static int setTrackFilters(int handle, String filters) {
        return nativeSetTrackFilters(handle, filters.getBytes(StandardCharsets.UTF_8));
    }

    /** Ends a running crossfade now, see {@code me_finish_fade()}. */
    public static native int finishFade();

    /** Test hook: whether the gain cache keeps a value for this name. */
    public static boolean gainCacheKeeps(String path) {
        return nativeGainCacheKeeps(path.getBytes(StandardCharsets.UTF_8)) == 1;
    }

    public static Status status() {
        double[] values = nativeStatus();
        return values == null ? null : new Status(values);
    }

    /** The oldest event, or null. */
    public static Event pollEvent() {
        int[] values = nativePollEvent();
        return values == null ? null : new Event(values);
    }

    public static Output output() {
        long[] values = nativeOutput();
        return values == null ? null : new Output(values);
    }

    public static native int shutdown();

    public static native int pause(boolean paused);

    public static native int seek(double seconds);

    public static native int skip();

    public static native int stop();

    public static native int setVolume(float gain);

    /** Ends the current or queued track at this position in seconds; 0 = the whole file. */
    public static native int setTrackEnd(int handle, double seconds);

    /** The tempo of one current or queued track, on top of {@link #setSpeed}. */
    public static native int setTrackSpeed(int handle, double factor);

    /** Linear crossfade into the queued track at a track's end; 0 = gapless. */
    public static native int setCrossfade(double seconds);

    /** Test hook: the log level of the shared FFmpeg. */
    public static native int debugFfmpegLogLevel();

    /** Test hook: while set, every output open is refused. */
    public static native void debugRefuseOutput(boolean refuse);

    /** Test hook: streams of more than {@code channels} channels are refused; 0 = none. */
    public static native void debugRefuseAbove(int channels);

    /** Test hook: au_set_source_layout(); offline, after init. */
    public static native void debugFollowSource(int maxChannels);

    /** Test hook: au_get_source_layout(), the channels the next render should have. */
    public static native int debugSourceChannels();

    /** Test hook: closes the stream as a lost device would. */
    public static native int debugDisconnect();

    /** Fills {@code out} (interleaved) and returns the frames that hold audio. */
    public static native int renderOffline(float[] out, int channels, int sampleRate);

    private static native int nativeInit(int channels);

    private static native int nativePlay(byte[] path);

    private static native int nativeQueue(byte[] path);

    private static native int nativeSetEqualizer(double[] values);

    private static native int nativeQueueMix(byte[] path, double start, double fade, boolean limitSum);

    private static native int nativeSetFilters(byte[] filters);
    private static native int nativeSetTrackFilters(int handle, byte[] filters);

    private static native int nativeGainCacheKeeps(byte[] path);

    private static native double[] nativeStatus();

    private static native int[] nativePollEvent();

    private static native long[] nativeOutput();

    private static native long nativeDecode(byte[] path);
}
