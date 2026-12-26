package com.antonkarpenko.ffmpegkit.ffaudio;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

/**
 * What the app once checked of its own Dolby and ALAC decoders, on the decoders of the shared
 * FFmpeg libraries. A real E-AC-3 JOC file is given with {@code -e dolbySample <name>}, in the
 * cache directory; {@code -e expectedOutputChannels <n>} is the surround output asked for, 6 else.
 */
@RunWith(AndroidJUnit4.class)
public class SharedDecoderParityTest {
    private static final String TAG = "MornyeDecoderTest";

    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final File dir = new File(context.getFilesDir(), "decoder-parity");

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

    private static String argument(String name) {
        return InstrumentationRegistry.getArguments().getString(name);
    }

    private interface Condition {
        boolean holds();
    }

    private static void await(String what, double seconds, Condition condition) {
        long deadline = System.nanoTime() + (long) (seconds * 1e9);
        while (!condition.holds()) {
            if (System.nanoTime() > deadline) fail("Timed out waiting for " + what);
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
    }

    private void start(int channels) {
        assertEquals("init", 0, FFaudioEngine.init(channels));
        assertEquals(0, FFaudioEngine.setVolume(0.2f));
    }

    private int play(File file) {
        int handle = FFaudioEngine.play(file.getPath());
        assertTrue("play: " + handle, handle > 0);
        await("the track", 5, () -> FFaudioEngine.status().handle == handle);
        return handle;
    }

    private static void awaitFinished(int handle, double seconds) {
        FFaudioEngine.Event[] ended = new FFaudioEngine.Event[1];
        await("the end", seconds, () -> {
            for (FFaudioEngine.Event next; (next = FFaudioEngine.pollEvent()) != null; ) {
                if (next.type == FFaudioEngine.EVENT_TRACK_ENDED && next.handle == handle) {
                    ended[0] = next;
                }
            }
            return ended[0] != null;
        });
        assertEquals("end reason, error " + ended[0].error,
                FFaudioEngine.END_FINISHED, ended[0].reason);
    }

    @Test
    public void theDolbyAndAlacDecodersArePresent() {
        String decoders = Fixtures.ffmpeg("-hide_banner", "-decoders");
        for (String name : new String[] {"ac3", "eac3", "alac"}) {
            assertTrue(name, decoders.matches("(?s).*\\n A[^ ]+ +" + name + " .*"));
        }
    }

    /** Once as the app opens the output, once with the channel count the old test expected. */
    private void playsInSurround(File file) {
        String expected = argument("expectedOutputChannels");
        int surround = expected == null ? 6 : Integer.parseInt(expected);
        for (int channels : new int[] {FFaudioEngine.DEVICE_CHANNELS, surround}) {
            start(channels);
            int handle = play(file);
            await("the position", 5, () -> FFaudioEngine.status().position > 0.2);
            Log.i(TAG, file.getName() + " requested=" + channels + " " + FFaudioEngine.output());
            if (channels != FFaudioEngine.DEVICE_CHANNELS) {
                assertEquals(channels, FFaudioEngine.output().channels);
            }
            awaitFinished(handle, 30);
            assertEquals(0, FFaudioEngine.shutdown());
        }
    }

    private File surround(String codec) {
        File file = Fixtures.sine(dir, codec + ".m4a", 48000, 6, 2, "-c:a", codec, "-f", "mp4");
        String info = Fixtures.ffmpeg("-hide_banner", "-i", file.getPath(), "-f", "null", "-");
        assertTrue(info, info.contains("Audio: " + codec) && info.contains("5.1"));
        return file;
    }

    @Test
    public void aSurroundEac3FilePlays() {
        playsInSurround(surround("eac3"));
    }

    @Test
    public void aSurroundAc3FilePlays() {
        playsInSurround(surround("ac3"));
    }

    @Test
    public void aSuppliedEac3JocFilePlays() {
        String sample = argument("dolbySample");
        Assume.assumeTrue("needs -e dolbySample <file in the cache directory>", sample != null);
        playsInSurround(new File(context.getCacheDir(), sample));
    }

    @Test
    public void alacPlaysAndSeeks() {
        start(FFaudioEngine.DEVICE_CHANNELS);
        for (int bits : new int[] {16, 24}) {
            File source = Fixtures.sine(dir, "source-" + bits + ".wav", 44100, 2, 4,
                    "-c:a", "pcm_s" + bits + "le");
            File encoded = new File(dir, "lossless-" + bits + ".m4a");
            Fixtures.ffmpeg("-v", "error", "-y", "-i", source.getPath(), "-c:a", "alac",
                    "-sample_fmt", bits == 16 ? "s16p" : "s32p", encoded.getPath());
            int handle = play(encoded);
            await("the duration", 3, () -> FFaudioEngine.status().duration > 0);
            assertEquals(bits + " bit", 4, FFaudioEngine.status().duration, 0.05);
            await("the position", 3, () -> FFaudioEngine.status().position > 0.2);
            assertEquals(0, FFaudioEngine.seek(2.5));
            await("the seek", 2,
                    () -> Math.abs(FFaudioEngine.status().position - 2.5) <= 0.15);
            awaitFinished(handle, 6);
        }
    }
}
