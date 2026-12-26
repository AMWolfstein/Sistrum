package com.antonkarpenko.ffmpegkit.ffaudio;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.antonkarpenko.ffmpegkit.FFmpegKit;
import com.antonkarpenko.ffmpegkit.FFmpegSession;
import com.antonkarpenko.ffmpegkit.ReturnCode;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Plays real files through the engine on a device. Quiet: the engine volume stays low. */
@RunWith(AndroidJUnit4.class)
public class FFaudioEngineTest {
    private static final String TAG = "MornyeEngineTest";

    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final File dir = new File(context.getFilesDir(), "ffaudio-test");
    private final List<FFaudioEngine.Event> events = new ArrayList<>();

    @Before
    public void prepare() {
        delete();
        assertTrue(dir.mkdirs());
    }

    @After
    public void cleanUp() {
        FFaudioEngine.shutdown();
        delete();
    }

    private void delete() {
        File[] files = dir.listFiles();
        if (files != null) for (File file : files) file.delete();
        dir.delete();
    }

    private void start(int channels) {
        assertEquals("init", 0, FFaudioEngine.init(channels));
        assertEquals(0, FFaudioEngine.setVolume(channels == FFaudioEngine.OFFLINE ? 1f : 0.2f));
        events.clear();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private interface Condition {
        boolean holds();
    }

    private static void await(String what, double seconds, Condition condition) {
        long deadline = System.nanoTime() + (long) (seconds * 1e9);
        while (!condition.holds()) {
            if (System.nanoTime() > deadline) fail("Timed out waiting for " + what);
            sleep(10);
        }
    }

    private FFaudioEngine.Event event(int type, int handle) {
        for (FFaudioEngine.Event next; (next = FFaudioEngine.pollEvent()) != null; ) {
            events.add(next);
        }
        for (FFaudioEngine.Event event : events) {
            if (event.type == type && event.handle == handle) return event;
        }
        return null;
    }

    private FFaudioEngine.Event awaitEvent(int type, int handle, double seconds) {
        await("event " + type + " of track " + handle, seconds, () -> event(type, handle) != null);
        return event(type, handle);
    }

    private int play(File file) {
        int handle = FFaudioEngine.play(file.getPath());
        assertTrue("play: " + handle, handle > 0);
        return handle;
    }

    private void awaitStarted(int handle) {
        awaitEvent(FFaudioEngine.EVENT_TRACK_STARTED, handle, 5);
        await("track " + handle + " audible", 5, () -> FFaudioEngine.status().handle == handle);
    }

    private FFaudioEngine.Event awaitEnd(int handle, double seconds, int reason) {
        FFaudioEngine.Event ended =
                awaitEvent(FFaudioEngine.EVENT_TRACK_ENDED, handle, seconds);
        assertEquals("end reason, error " + ended.error, reason, ended.reason);
        return ended;
    }

    private void playsInFull(File file, double seconds) {
        FFaudioEngine.Output before = FFaudioEngine.output();
        int handle = play(file);
        awaitEnd(handle, seconds + 5, FFaudioEngine.END_FINISHED);
        sleep(100);
        FFaudioEngine.Output after = FFaudioEngine.output();
        long sound = after.soundFrames - before.soundFrames;
        double heard = (double) sound / after.sampleRate;
        Log.i(TAG, "played " + file.getName() + " soundSeconds=" + heard + " underruns="
                + after.underruns);
        assertEquals(file.getName() + " played in full", seconds, heard, 0.1);
    }

    @Test
    public void recordsTheDeviceAndStream() {
        start(FFaudioEngine.DEVICE_CHANNELS);
        int handle = play(Fixtures.sine(dir, "record.wav", 48000, 2, 2, "-c:a", "pcm_s16le"));
        awaitStarted(handle);
        sleep(1000);
        FFaudioEngine.Output output = FFaudioEngine.output();
        String route = "unknown";
        AudioManager audio = context.getSystemService(AudioManager.class);
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (device.getId() == output.deviceId) route = "type " + device.getType();
        }
        Log.i(TAG, "device=" + Build.MODEL + " android=" + Build.VERSION.RELEASE + " abi="
                + Build.SUPPORTED_ABIS[0] + " route=" + route + " " + output);
        assertTrue(output.open);
        assertTrue(output.callbacks > 0);
        assertTrue(output.soundFrames > 0);
    }

    @Test
    public void playsEveryFormatInFull() {
        start(FFaudioEngine.DEVICE_CHANNELS);
        String[][] formats = {
                {"mp3", "-c:a", "libmp3lame"},
                {"16.flac", "-c:a", "flac", "-sample_fmt", "s16"},
                {"24.flac", "-c:a", "flac", "-sample_fmt", "s32", "-bits_per_raw_sample", "24"},
                {"wav", "-c:a", "pcm_s16le"},
                {"aac.m4a", "-c:a", "aac"},
                {"alac.m4a", "-c:a", "alac"},
                {"opus", "-c:a", "libopus"},
                {"ogg", "-c:a", "libvorbis"},
                {"wv", "-c:a", "wavpack"},
        };
        int cases = 0;
        for (String[] format : formats) {
            // Opus has no 44.1 kHz.
            int[] rates = format[0].equals("opus") ? new int[] {24000, 48000}
                    : new int[] {44100, 48000};
            String[] codec = java.util.Arrays.copyOfRange(format, 1, format.length);
            for (int rate : rates) {
                for (int channels = 1; channels <= 2; channels++) {
                    String name = rate + "-" + channels + "." + format[0];
                    playsInFull(Fixtures.sine(dir, name, rate, channels, 1, codec), 1);
                    cases++;
                }
            }
        }
        assertEquals(36, cases);
    }

    /** The rest of the app's formats; DSD is in FFaudioPlaybackTest. */
    @Test
    public void playsSurroundHighLowAndOlderFormatsInFull() {
        start(FFaudioEngine.DEVICE_CHANNELS);
        // File name, rate, channels, encoder.
        String[][] formats = {
                {"24.wav", "48000", "2", "pcm_s24le"},
                {"32.wav", "48000", "2", "pcm_s32le"},
                {"float.wav", "48000", "2", "pcm_f32le"},
                {"16.aiff", "44100", "2", "pcm_s16be"},
                {"24.aiff", "96000", "2", "pcm_s24be"},
                {"wma", "44100", "2", "wmav2"},
                {"ac3", "48000", "1", "ac3"},
                {"ac3", "48000", "2", "ac3"},
                {"eac3", "48000", "1", "eac3"},
                {"eac3", "48000", "2", "eac3"},
                {"surround.wav", "48000", "6", "pcm_s16le"},
                {"surround.flac", "48000", "6", "flac"},
                {"surround.m4a", "48000", "6", "aac"},
                {"surround.opus", "48000", "6", "libopus"},
                {"low.mp3", "8000", "1", "libmp3lame"},
                {"low.wav", "8000", "1", "pcm_s16le"},
                {"low.m4a", "11025", "2", "aac"},
                {"high.flac", "192000", "2", "flac"},
                {"high.wav", "176400", "2", "pcm_s24le"},
                {"high.m4a", "96000", "2", "alac"},
                {"high.wv", "192000", "2", "wavpack"},
        };
        for (String[] format : formats) {
            String name = format[1] + "-" + format[2] + "." + format[0];
            playsInFull(Fixtures.sine(dir, name, Integer.parseInt(format[1]),
                    Integer.parseInt(format[2]), 1, "-c:a", format[3]), 1);
        }
    }

    @Test
    public void anHourLongFileKnowsItsLengthAndPlaysToItsEndAfterASeek() {
        start(FFaudioEngine.DEVICE_CHANNELS);
        int handle = play(Fixtures.sine(dir, "long.flac", 44100, 2, 3600, "-c:a", "flac"));
        await("the duration", 3, () -> FFaudioEngine.status().duration > 0);
        assertEquals(3600, FFaudioEngine.status().duration, 0.1);
        assertEquals(0, FFaudioEngine.seek(3596));
        await("the seek", 3, () -> FFaudioEngine.status().position >= 3596);
        awaitEnd(handle, 10, FFaudioEngine.END_FINISHED);
    }

    /** FFmpeg has no AC-4 decoder; no decoder is needed to refuse it, so only the entry says it. */
    @Test
    public void anAc4FileIsRefusedAsUnsupported() throws IOException {
        start(FFaudioEngine.DEVICE_CHANNELS);
        File file = Fixtures.sine(dir, "ac4.m4a", 48000, 2, 1, "-c:a", "aac");
        try (RandomAccessFile bytes = new RandomAccessFile(file, "rw")) {
            byte[] all = new byte[(int) bytes.length()];
            bytes.readFully(all);
            String text = new String(all, StandardCharsets.ISO_8859_1);
            // The AAC header inside the entry would name the codec again.
            for (String[] box : new String[][] {{"mp4a", "ac-4"}, {"esds", "free"}}) {
                int at = text.indexOf(box[0]);
                assertTrue(box[0], at > 0);
                bytes.seek(at);
                bytes.write(box[1].getBytes(StandardCharsets.ISO_8859_1));
            }
        }
        int handle = FFaudioEngine.play(file.getPath());
        assertTrue(handle > 0);
        FFaudioEngine.Event ended = awaitEvent(FFaudioEngine.EVENT_TRACK_ENDED, handle, 8);
        assertEquals(FFaudioEngine.END_ERROR, ended.reason);
        assertEquals("unsupported", -11, ended.error);
    }

    /** Whether no callback runs for half a second. */
    private static boolean resting() {
        long callbacks = FFaudioEngine.output().callbacks;
        sleep(500);
        return FFaudioEngine.output().callbacks == callbacks;
    }

    @Test
    public void theOutputRestsWhileNothingPlaysAndComesBackForACommand() {
        start(FFaudioEngine.DEVICE_CHANNELS);
        File song = Fixtures.sine(dir, "rest.wav", 48000, 2, 8, "-c:a", "pcm_s16le");
        await("rests before the first song", 5, FFaudioEngineTest::resting);

        int handle = play(song);
        awaitStarted(handle);
        await("position advances", 3, () -> FFaudioEngine.status().position > 0.3);

        assertEquals(0, FFaudioEngine.pause(true));
        await("rests while paused", 5, FFaudioEngineTest::resting);
        assertTrue(FFaudioEngine.output().open);
        double paused = FFaudioEngine.status().position;

        // The output rests again after a seek; the position follows once it plays.
        assertEquals(0, FFaudioEngine.seek(5));
        await("rests after the seek", 5, FFaudioEngineTest::resting);

        long sound = FFaudioEngine.output().soundFrames;
        assertEquals(0, FFaudioEngine.pause(false));
        await("sound again", 1, () -> FFaudioEngine.output().soundFrames > sound);
        await("plays on from the seek", 3, () -> FFaudioEngine.status().position > 5.3);
        assertTrue("was at " + paused, paused < 4);

        assertEquals(0, FFaudioEngine.stop());
        awaitEvent(FFaudioEngine.EVENT_TRACK_ENDED, handle, 3);
        await("rests after stop", 5, FFaudioEngineTest::resting);

        long before = FFaudioEngine.output().soundFrames;
        int again = play(song);
        await("the next song is heard", 2,
                () -> FFaudioEngine.output().soundFrames > before);
        awaitStarted(again);
        // A stream that is lost while it rests is opened anew for the next command.
        assertEquals(0, FFaudioEngine.pause(true));
        await("rests again", 5, FFaudioEngineTest::resting);
        int reopened = FFaudioEngine.output().reopenCount;
        assertEquals(0, FFaudioEngine.debugDisconnect());
        await("opened anew", 5, () -> FFaudioEngine.output().reopenCount > reopened);
        long silent = FFaudioEngine.output().soundFrames;
        assertEquals(0, FFaudioEngine.pause(false));
        await("sound on the new stream", 2,
                () -> FFaudioEngine.output().soundFrames > silent);
    }

    @Test
    public void localFilePlaysPausesSeeksStopsReopensAndChangesTrack() {
        start(FFaudioEngine.DEVICE_CHANNELS);
        File first = Fixtures.sine(dir, "first.wav", 44100, 2, 6, "-c:a", "pcm_s16le");
        File second = Fixtures.sine(dir, "second.flac", 48000, 2, 1, "-c:a", "flac");
        int handle = play(first);
        awaitStarted(handle);
        assertEquals(6, FFaudioEngine.status().duration, 0.05);
        await("position advances", 3, () -> FFaudioEngine.status().position > 0.3);

        assertEquals(0, FFaudioEngine.pause(true));
        await("paused", 2, () -> FFaudioEngine.status().paused);
        sleep(300);
        double paused = FFaudioEngine.status().position;
        long sound = FFaudioEngine.output().soundFrames;
        sleep(300);
        assertEquals(paused, FFaudioEngine.status().position, 0.001);
        assertEquals("sound while paused", sound, FFaudioEngine.output().soundFrames);
        assertEquals(0, FFaudioEngine.pause(false));
        await("resumed", 3, () -> FFaudioEngine.status().position > paused + 0.2);

        assertEquals(0, FFaudioEngine.seek(4));
        await("seek forward", 3, () -> {
            double position = FFaudioEngine.status().position;
            return position >= 3.8 && position < 5;
        });
        assertEquals(0, FFaudioEngine.seek(1));
        await("seek back", 3, () -> {
            double position = FFaudioEngine.status().position;
            return position >= 0.8 && position < 2.5;
        });

        assertEquals(0, FFaudioEngine.stop());
        awaitEnd(handle, 3, FFaudioEngine.END_SKIPPED);
        await("stopped", 2, () -> FFaudioEngine.status().handle == 0);

        int again = play(first);
        awaitStarted(again);
        await("plays again", 3, () -> FFaudioEngine.status().position > 0.2);
        int changed = play(second);
        awaitEnd(again, 3, FFaudioEngine.END_SKIPPED);
        awaitStarted(changed);
        awaitEnd(changed, 5, FFaudioEngine.END_FINISHED);

        // Near the end it drains, completes and can play again.
        for (int round = 0; round < 3; round++) {
            int near = play(second);
            awaitStarted(near);
            assertEquals(0, FFaudioEngine.seek(0.8));
            awaitEnd(near, 3, FFaudioEngine.END_FINISHED);
        }

        int current = play(second);
        int queued = FFaudioEngine.queue(first.getPath());
        assertTrue(queued > 0);
        awaitEnd(current, 5, FFaudioEngine.END_FINISHED);
        awaitStarted(queued);
        assertEquals(0, FFaudioEngine.skip());
        awaitEnd(queued, 3, FFaudioEngine.END_SKIPPED);
        Log.i(TAG, "transport " + FFaudioEngine.output());
    }

    @Test
    public void truncatedNonAudioMissingAndDeadSourcesFailAndTheNextFilePlays()
            throws IOException {
        start(FFaudioEngine.DEVICE_CHANNELS);
        File good = Fixtures.sine(dir, "good.wav", 48000, 2, 0.5, "-c:a", "pcm_s16le");
        File truncated = Fixtures.sine(dir, "truncated.flac", 96000, 2, 2,
                "-c:a", "flac", "-sample_fmt", "s32", "-bits_per_raw_sample", "24");
        try (RandomAccessFile file = new RandomAccessFile(truncated, "rw")) {
            file.setLength(file.length() / 2);
        }
        File text = new File(dir, "text.flac");
        byte[] bytes = new byte[64 * 1024];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) (i * 31);
        try (FileOutputStream out = new FileOutputStream(text)) {
            out.write(bytes);
        }
        Map<String, String> sources = new java.util.LinkedHashMap<>();
        sources.put("truncated", truncated.getPath());
        sources.put("non-audio", text.getPath());
        sources.put("missing", new File(dir, "missing.flac").getPath());
        sources.put("dead descriptor", "/proc/self/fd/99999");
        List<String> silent = new ArrayList<>();
        for (Map.Entry<String, String> source : sources.entrySet()) {
            int handle = FFaudioEngine.play(source.getValue());
            assertTrue(handle > 0);
            FFaudioEngine.Event ended =
                    awaitEvent(FFaudioEngine.EVENT_TRACK_ENDED, handle, 8);
            Log.i(TAG, source.getKey() + " reason=" + ended.reason + " error=" + ended.error);
            if (ended.reason != FFaudioEngine.END_ERROR || ended.error >= 0) {
                silent.add(source.getKey());
            }
            playsInFull(good, 0.5);
        }
        assertTrue("sources that reported no error: " + silent, silent.isEmpty());
    }

    /** Sample-exact: nothing of 16 or 24 bit FLAC is lost, also after seeking. */
    @Test
    public void flacKeepsEverySampleAndSeeksExactly() throws IOException {
        start(FFaudioEngine.OFFLINE);
        final int frames = 15000;
        for (int[] format : new int[][] {{16, 44100}, {24, 96000}}) {
            for (int channels = 1; channels <= 2; channels++) {
                int bits = format[0];
                int rate = format[1];
                int max = (1 << (bits - 1)) - 1;
                int[] values = {0, 1, -1, max, -max - 1, 0x1235, -0x1235, 127};
                int[] samples = new int[frames * channels];
                for (int i = 0; i < samples.length; i++) samples[i] = values[i % values.length];
                String name = bits + "-" + channels;
                File wav = Fixtures.wav(dir, name + ".wav", rate, channels, bits, samples);
                File flac = new File(dir, name + ".flac");
                Fixtures.ffmpeg("-y", "-i", wav.getPath(), "-c:a", "flac",
                        "-compression_level", "5", flac.getPath());
                for (int first : new int[] {0, 5001, 14999, 15000, 17, 4096, 4097}) {
                    compare(flac, samples, channels, rate, bits, first);
                }
                Log.i(TAG, "sample-exact " + bits + " bit " + rate + " Hz " + channels + " ch");
            }
        }
    }

    private void compare(File file, int[] samples, int channels, int rate, int bits, int first) {
        float[] buffer = new float[997 * channels];
        FFaudioEngine.renderOffline(new float[channels], channels, rate);
        FFaudioEngine.stop();
        FFaudioEngine.renderOffline(new float[channels], channels, rate);
        int handle = play(file);
        if (first > 0) assertEquals(0, FFaudioEngine.seek((double) first / rate));
        int frame = first;
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (event(FFaudioEngine.EVENT_TRACK_ENDED, handle) == null) {
            assertTrue("offline render stalled", System.nanoTime() < deadline);
            int got = FFaudioEngine.renderOffline(buffer, channels, rate);
            assertTrue("render: " + got, got >= 0);
            for (int i = 0; i < got * channels; i++) {
                int index = frame * channels + i;
                assertTrue("extra samples", index < samples.length);
                float expected = samples[index] / (float) (1 << (bits - 1));
                if (buffer[i] != expected) {
                    fail("sample " + index + " from " + first + ": " + buffer[i] + " != "
                            + expected);
                }
            }
            frame += got;
            if (got == 0) sleep(5);
        }
        assertEquals("frames from " + first, samples.length / channels, frame);
        events.clear();
    }

    @Test
    public void survivesRepeatedInitAndShutdown() {
        File file = Fixtures.sine(dir, "cycle.wav", 48000, 2, 2, "-c:a", "pcm_s16le");
        start(FFaudioEngine.DEVICE_CHANNELS);
        assertEquals(0, FFaudioEngine.shutdown());
        int threads = new File("/proc/self/task").list().length;
        int descriptors = new File("/proc/self/fd").list().length;
        for (int cycle = 0; cycle < 25; cycle++) {
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = play(file);
            // Shut down while opening on some rounds and while audible on the others.
            if (cycle % 2 == 0) awaitStarted(handle);
            assertEquals(0, FFaudioEngine.shutdown());
        }
        sleep(500);
        int threadsAfter = new File("/proc/self/task").list().length;
        int descriptorsAfter = new File("/proc/self/fd").list().length;
        Log.i(TAG, "25 cycles threads " + threads + " -> " + threadsAfter + " descriptors "
                + descriptors + " -> " + descriptorsAfter);
        assertTrue("threads grow", threadsAfter <= threads + 3);
        assertTrue("descriptors grow", descriptorsAfter <= descriptors + 3);
    }

    @Test
    public void reopensAfterAForcedStreamLoss() {
        start(FFaudioEngine.DEVICE_CHANNELS);
        int handle = play(Fixtures.sine(dir, "lost.wav", 48000, 2, 4, "-c:a", "pcm_s16le"));
        awaitStarted(handle);
        sleep(500);
        for (int round = 1; round <= 3; round++) {
            assertEquals(0, FFaudioEngine.debugDisconnect());
            final int reopens = round;
            await("reopen " + round, 3, () -> {
                FFaudioEngine.Output output = FFaudioEngine.output();
                return output.open && output.reopenCount == reopens;
            });
            long callbacks = FFaudioEngine.output().callbacks;
            double position = FFaudioEngine.status().position;
            await("plays after reopen " + round, 3, () ->
                    FFaudioEngine.output().callbacks > callbacks
                            && FFaudioEngine.status().position > position);
        }
        awaitEnd(handle, 8, FFaudioEngine.END_FINISHED);
        Log.i(TAG, "forced reopen " + FFaudioEngine.output());
    }

    @Test
    public void opensOneToEightChannels() {
        for (int channels = 1; channels <= 8; channels++) {
            start(channels);
            File file = Fixtures.sine(dir, "channels.wav", 48000, 2, 0.5, "-c:a", "pcm_s16le");
            playsInFull(file, 0.5);
            FFaudioEngine.Output output = FFaudioEngine.output();
            Log.i(TAG, "requested channels=" + channels + " " + output);
            // 5 and 7 have no Android mask in the engine's order: they open as 5.1 and 7.1.
            int expected = channels == 5 ? 6 : channels == 7 ? 8 : channels;
            assertEquals(expected, output.channels);
            assertEquals(0, FFaudioEngine.shutdown());
        }
    }

    @Test
    public void ffmpegKitSessionsFinishWhileMusicPlays() {
        File source = Fixtures.sine(dir, "work.flac", 44100, 2, 30, "-c:a", "flac");
        start(FFaudioEngine.DEVICE_CHANNELS);
        int handle = play(Fixtures.sine(dir, "music.wav", 48000, 2, 4, "-c:a", "pcm_s16le"));
        awaitStarted(handle);
        File decoded = new File(dir, "decoded.wav");
        FFmpegSession decode = FFmpegKit.executeWithArguments(new String[] {
                "-y", "-i", source.getPath(), "-ar", "96000", "-c:a", "pcm_s16le",
                decoded.getPath()});
        assertTrue("decode", ReturnCode.isSuccess(decode.getReturnCode()));
        assertEquals(30 * 96000 * 4, decoded.length(), 96000);
        FFmpegSession analysis = FFmpegKit.executeWithArguments(new String[] {
                "-i", source.getPath(), "-af", "ebur128", "-f", "null", "-"});
        assertTrue("analysis", ReturnCode.isSuccess(analysis.getReturnCode()));
        awaitEnd(handle, 8, FFaudioEngine.END_FINISHED);
        Log.i(TAG, "FFmpegKit beside playback " + FFaudioEngine.output());
    }

    @Test
    public void processHoldsOneFfmpegSetAndNoSdl() throws IOException {
        Fixtures.ffmpeg("-version");
        start(FFaudioEngine.DEVICE_CHANNELS);
        Pattern pattern = Pattern.compile("(/\\S*?/(lib(?:av[a-z]+|swresample|SDL\\w*|ffaudio|mornye_engine)\\.so))");
        Map<String, Set<String>> libraries = new HashMap<>();
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/self/maps"))) {
            for (String line; (line = reader.readLine()) != null; ) {
                assertTrue("SDL mapped: " + line, !line.contains("SDL"));
                Matcher matcher = pattern.matcher(line);
                if (!matcher.find()) continue;
                libraries.computeIfAbsent(matcher.group(2), name -> new TreeSet<>())
                        .add(matcher.group(1));
            }
        }
        for (Map.Entry<String, Set<String>> entry : libraries.entrySet()) {
            Log.i(TAG, "mapped " + entry.getKey() + " " + entry.getValue().size() + " time(s)");
        }
        for (String name : new String[] {"libavutil.so", "libavcodec.so", "libavformat.so",
                "libavfilter.so", "libswresample.so", "libffaudio.so", "libmornye_engine.so"}) {
            assertTrue(name + " not mapped by name", libraries.containsKey(name));
            assertEquals(name, 1, libraries.get(name).size());
        }
    }
}
