package com.antonkarpenko.ffmpegkit.ffaudio;

import java.nio.charset.StandardCharsets;

/**
 * The native engine (FFaudio played through Oboe), one per process, as the device tests of this
 * module drive it. The app uses it from Dart (lib/ffaudio.dart). Methods returning int give 0 or a negative result code.
 */
public final class FFaudioEngine {
    /** Channel counts for {@link #init} besides 1..8. */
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

    /** Decodes the whole file beside playback; its frames, or a negative result code. */
    public static long decode(String path) {
        return nativeDecode(path.getBytes(StandardCharsets.UTF_8));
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

    /** Linear crossfade into the queued track at a track's end; 0 = gapless. */
    public static native int setCrossfade(double seconds);

    /** Test hook: the log level of the shared FFmpeg. */
    public static native int debugFfmpegLogLevel();

    /** Test hook: while set, every output open is refused. */
    public static native void debugRefuseOutput(boolean refuse);

    /** Test hook: closes the stream as a lost device would. */
    public static native int debugDisconnect();

    /** Fills {@code out} (interleaved) and returns the frames that hold audio. */
    public static native int renderOffline(float[] out, int channels, int sampleRate);

    private static native int nativeInit(int channels);

    private static native int nativePlay(byte[] path);

    private static native int nativeQueue(byte[] path);

    private static native double[] nativeStatus();

    private static native int[] nativePollEvent();

    private static native long[] nativeOutput();

    private static native long nativeDecode(byte[] path);
}
