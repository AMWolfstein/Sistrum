package com.antonkarpenko.ffmpegkit.ffaudio;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.media.AudioManager;
import android.os.Process;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * What the production deck relies on: lost and refused outputs, cut and stalled sources, network
 * streams, DSD and Hi-Res as PCM, a call's audio route and logs without names.
 */
@RunWith(AndroidJUnit4.class)
public class FFaudioPlaybackTest {
    private static final String TAG = "MornyePlaybackTest";
    private static final int RATE = 48000;
    private static final int DSD64 = 2822400;

    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final File dir = new File(context.getFilesDir(), "ffaudio-playback");
    private final List<FFaudioEngine.Event> events = new ArrayList<>();

    @Before
    public void prepare() {
        delete();
        assertTrue(dir.mkdirs());
    }

    @After
    public void cleanUp() {
        FFaudioEngine.debugRefuseOutput(false);
        FFaudioEngine.shutdown();
        delete();
    }

    // ---- output ----

    @Test
    public void aRefusedOutputFailsInitAndALostOneIsRetriedUntilItOpens() throws IOException {
        FFaudioEngine.debugRefuseOutput(true);
        assertTrue("init with a refused output", FFaudioEngine.init(0) < 0);
        FFaudioEngine.debugRefuseOutput(false);
        start(FFaudioEngine.DEVICE_CHANNELS);
        int handle = play(tone("lost.wav", 30));
        awaitStarted(handle);

        FFaudioEngine.debugRefuseOutput(true);
        assertEquals(0, FFaudioEngine.debugDisconnect());
        await("output closed", 3, () -> !FFaudioEngine.output().open);
        // Past the 20 quick attempts, which take 5 seconds.
        sleep(8000);
        assertTrue(!FFaudioEngine.output().open);
        double position = FFaudioEngine.status().position;
        FFaudioEngine.debugRefuseOutput(false);
        await("opened again", 5, () -> FFaudioEngine.output().open);
        await("plays on", 3, () -> FFaudioEngine.status().position > position + 0.3);
        assertEquals(handle, FFaudioEngine.status().handle);
        Log.i(TAG, "after a refused output " + FFaudioEngine.output());
    }

    // ---- cut and stalled sources ----

    @Test
    public void cutMp3AndM4aPlayWhatIsThereReportTruncationAndTheQueueGoesOn()
            throws IOException {
        start(FFaudioEngine.DEVICE_CHANNELS);
        File good = tone("good.wav", 0.5);
        File mp3 = cut(Fixtures.sine(dir, "cut.mp3", 44100, 2, 6, "-c:a", "libmp3lame"));
        File m4a = cut(Fixtures.sine(dir, "cut.m4a", 44100, 2, 6,
                "-c:a", "aac", "-movflags", "+faststart"));
        for (File source : new File[] {mp3, m4a}) {
            int handle = play(source);
            int next = FFaudioEngine.queue(good.getPath());
            FFaudioEngine.Event ended = awaitEnded(handle, 12);
            Log.i(TAG, source.getName() + " reason=" + ended.reason + " error=" + ended.error);
            assertEquals(source.getName(), FFaudioEngine.END_ERROR, ended.reason);
            assertEquals(source.getName(), FFaudioEngine.ERROR_TRUNCATED, ended.error);
            assertEquals(source.getName() + " queue", FFaudioEngine.END_FINISHED,
                    awaitEnded(next, 8).reason);
        }
    }

    @Test
    public void aStalledServerHoldsUpNeitherANewerSourceNorStopNorShutdown() throws IOException {
        File good = tone("good.wav", 2);
        // Nothing at all, so the open waits; then headers and the first seconds, so a read waits.
        for (double sent : new double[] {0, 8}) {
            try (Server server = new Server(tone("long.wav", 60))) {
                server.stallAfter = sent == 0 ? 0 : (long) (sent * RATE * 4);
                start(FFaudioEngine.DEVICE_CHANNELS);
                String url = server.url("long.wav");

                int stalled = FFaudioEngine.play(url);
                sleep(1500);
                long began = System.nanoTime();
                int newer = play(good);
                awaitStarted(newer);
                assertTrue("newer source late " + since(began), since(began) < 2);
                assertEquals(FFaudioEngine.END_SKIPPED, awaitEnded(stalled, 3).reason);
                if (sent == 0) {
                    assertTrue("a replaced source started",
                            event(FFaudioEngine.EVENT_TRACK_STARTED, stalled) == null);
                }

                stalled = FFaudioEngine.play(url);
                sleep(1500);
                began = System.nanoTime();
                assertEquals(0, FFaudioEngine.stop());
                assertTrue("stop waits " + since(began), since(began) < 0.5);
                assertEquals(FFaudioEngine.END_SKIPPED, awaitEnded(stalled, 3).reason);

                FFaudioEngine.play(url);
                sleep(1500);
                began = System.nanoTime();
                assertEquals(0, FFaudioEngine.shutdown());
                Log.i(TAG, "stalled after " + sent + " s: shutdown " + since(began) + " s");
                assertTrue("shutdown waits " + since(began), since(began) < 3);
            }
        }
    }

    // ---- network ----

    @Test
    public void aGapInAStreamCountsAsNetworkWaitAndNotAsShortfall() throws IOException {
        try (Server server = new Server(tone("gap.wav", 6))) {
            server.pauseAfter = 2L * RATE * 4;
            server.pauseMillis = 5000;
            start(FFaudioEngine.DEVICE_CHANNELS);
            FFaudioEngine.Output before = FFaudioEngine.output();
            int handle = FFaudioEngine.play(server.url("gap.wav"));
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 25).reason);
            FFaudioEngine.Output after = FFaudioEngine.output();
            Log.i(TAG, "gap " + after);
            assertTrue("network frames", after.networkFrames > before.networkFrames);
            assertEquals("shortfall", before.shortfallFrames, after.shortfallFrames);
        }
    }

    @Test
    public void aNetworkSeekAsksForARangeAndADroppedConnectionContinues() throws IOException {
        // Far enough ahead that reading on to the target is not cheaper than asking for it.
        try (Server server = new Server(tone("range.wav", 300))) {
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = FFaudioEngine.play(server.url("range.wav"));
            awaitStarted(handle);
            assertEquals(0, FFaudioEngine.seek(250));
            await("seek", 5, () -> FFaudioEngine.status().position >= 249.5);
            assertTrue("no range request " + server.ranges, server.ranges.stream()
                    .anyMatch(from -> from > 200L * RATE * 4));
        }
        try (Server server = new Server(tone("drop.wav", 6))) {
            server.dropAfter = 2L * RATE * 4;
            int handle = FFaudioEngine.play(server.url("drop.wav"));
            long sound = FFaudioEngine.output().soundFrames;
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 25).reason);
            sleep(200);
            FFaudioEngine.Output output = FFaudioEngine.output();
            double heard = (double) (output.soundFrames - sound) / output.sampleRate;
            Log.i(TAG, "dropped connection: heard " + heard + " s, ranges " + server.ranges);
            assertEquals(6, heard, 0.3);
            assertTrue("no continuing request", server.ranges.size() > 1);
        }
        try (Server server = new Server(tone("gone.wav", 20))) {
            server.dropAfter = 2L * RATE * 4;
            server.goneAfterDrop = true;
            int handle = FFaudioEngine.play(server.url("gone.wav"));
            long began = System.nanoTime();
            // FFmpeg reconnects with growing waits (up to 30 s each) before it gives up.
            FFaudioEngine.Event ended = awaitEnded(handle, 150);
            Log.i(TAG, "connection gone: reason=" + ended.reason + " error=" + ended.error
                    + " after " + since(began) + " s, requests " + server.ranges.size());
            assertEquals(FFaudioEngine.END_ERROR, ended.reason);
            assertTrue(ended.error < 0);
        }
    }

    @Test
    public void hlsPlaysInFull() throws IOException {
        File playlist = new File(dir, "live.m3u8");
        Fixtures.ffmpeg("-y", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
                "-t", "6", "-c:a", "aac", "-f", "hls", "-hls_time", "2",
                "-hls_playlist_type", "vod", playlist.getPath());
        try (Server server = new Server(playlist)) {
            start(FFaudioEngine.DEVICE_CHANNELS);
            long sound = FFaudioEngine.output().soundFrames;
            int handle = FFaudioEngine.play(server.url("live.m3u8"));
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 20).reason);
            sleep(200);
            FFaudioEngine.Output output = FFaudioEngine.output();
            assertEquals(6, (double) (output.soundFrames - sound) / output.sampleRate, 0.3);
        }
    }

    @Test
    public void aSourceWithoutALengthEndsOnceAndTheQueueGoesOn() throws IOException {
        File song = Fixtures.sine(dir, "unsized.mp3", 44100, 2, 4, "-c:a", "libmp3lame");
        File next = tone("after-unsized.wav", 0.5);
        for (boolean chunked : new boolean[] {true, false}) {
            try (Server server = new Server(song)) {
                server.chunked = chunked;
                server.noLength = !chunked;
                start(FFaudioEngine.DEVICE_CHANNELS);
                long sound = FFaudioEngine.output().soundFrames;
                int handle = FFaudioEngine.play(server.url(song.getName()));
                int queued = FFaudioEngine.queue(next.getPath());
                String kind = chunked ? "chunked" : "closed without a length";
                assertEquals(kind, FFaudioEngine.END_FINISHED, awaitEnded(handle, 20).reason);
                assertEquals(kind, FFaudioEngine.END_FINISHED, awaitEnded(queued, 10).reason);
                sleep(500);
                FFaudioEngine.Output output = FFaudioEngine.output();
                assertEquals(kind, 4.5,
                        (double) (output.soundFrames - sound) / output.sampleRate, 0.4);
                assertEquals(kind + " " + server.ranges, 1, server.ranges.size());
                assertEquals(0, FFaudioEngine.shutdown());
            }
        }
    }

    @Test
    public void aStationWithoutALengthIsOpenedAgain() throws IOException {
        File song = Fixtures.sine(dir, "station.mp3", 44100, 2, 2, "-c:a", "libmp3lame");
        try (Server server = new Server(song)) {
            server.noLength = true;
            server.station = true;
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = FFaudioEngine.play(server.url(song.getName()));
            await("a second connection", 20, () -> server.ranges.size() > 1);
            assertEquals(null, event(FFaudioEngine.EVENT_TRACK_ENDED, handle));
        }
    }

    @Test
    public void aCompleteHlsStreamIsFinishedAlsoWhenNobodyAskedWhereItWas() throws IOException {
        try (Server server = new Server(hls("whole", 12))) {
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = FFaudioEngine.play(server.url("whole.m3u8"));
            awaitStarted(handle);
            sleep(14_000); // no poll until it has ended, as with a busy main isolate
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 10).reason);
        }
    }

    @Test
    public void anHlsStreamWhoseSegmentsAreGoneIsAnError() throws IOException {
        File playlist = hls("torn", 12);
        for (int i = 2; i < 8; i++) new File(dir, "torn" + i + ".ts").delete();
        try (Server server = new Server(playlist)) {
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = FFaudioEngine.play(server.url("torn.m3u8"));
            assertEquals(FFaudioEngine.END_ERROR, awaitEnded(handle, 60).reason);
        }
    }

    @Test
    public void aStreamThatReadsAgainAfterALossEndsAsFinished() throws IOException {
        try (Server server = new Server(tone("healed.wav", 12))) {
            server.dropAfter = 5L * RATE * 4;
            server.goneAfterDrop = true;
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = FFaudioEngine.play(server.url("healed.wav"));
            awaitStarted(handle);
            assertEquals(0, FFaudioEngine.pause(true));
            sleep(16_000); // past the engine's limit for a source that delivers nothing
            server.goneAfterDrop = false;
            assertEquals(0, FFaudioEngine.seek(0));
            sleep(1000);
            assertEquals(0, FFaudioEngine.pause(false));
            FFaudioEngine.Event ended = awaitEnded(handle, 30);
            Log.i(TAG, "healed: reason=" + ended.reason + " error=" + ended.error
                    + " requests " + server.ranges);
            assertEquals(FFaudioEngine.END_FINISHED, ended.reason);
        }
    }

    // ---- a lost server or network is reported in bounded time ----

    /** Seconds until the track ends with an error, from the start of the play call. */
    private double lost(String what, Server server, String name, double limit) {
        long began = System.nanoTime();
        int handle = FFaudioEngine.play(server.url(name));
        FFaudioEngine.Event ended = awaitEnded(handle, limit);
        double after = since(began);
        Log.i(TAG, what + ": reported after " + after + " s, requests " + server.ranges.size());
        assertEquals(what, FFaudioEngine.END_ERROR, ended.reason);
        assertTrue(what, ended.error < 0);
        return after;
    }

    @Test
    public void aServerThatGoesAwayMidTrackIsReportedInTime() throws IOException {
        File song = tone("away.wav", 30);
        start(FFaudioEngine.DEVICE_CHANNELS);
        for (String how : new String[] {"closed", "502", "silent"}) {
            try (Server server = new Server(song)) {
                if (how.equals("silent")) {
                    server.stallAfter = 2L * RATE * 4;
                } else {
                    server.dropAfter = 2L * RATE * 4;
                    server.afterDrop = how.equals("502") ? 502 : Server.CLOSED;
                }
                lost("mid-track, " + how, server, "away.wav", 25);
            }
        }
    }

    @Test
    public void aServerThatIsDownAtTheFirstOpenIsReportedInTime() throws IOException {
        File song = tone("down.wav", 30);
        start(FFaudioEngine.DEVICE_CHANNELS);
        for (String how : new String[] {"502", "silent", "no audio"}) {
            try (Server server = new Server(song)) {
                if (how.equals("502")) {
                    server.dropped = true;
                    server.afterDrop = 502;
                } else if (how.equals("silent")) {
                    server.stallAfter = 0;
                } else {
                    server.dropAfter = 30; // inside the WAV header
                    server.afterDrop = Server.CLOSED;
                }
                lost("first open, " + how, server, "down.wav", 20);
            }
        }
    }

    @Test
    public void aShortLossStillHeals() throws IOException {
        File song = tone("short.wav", 20);
        start(FFaudioEngine.DEVICE_CHANNELS);
        for (int how : new int[] {Server.CLOSED, 502}) {
            try (Server server = new Server(song)) {
                server.dropAfter = 2L * RATE * 4;
                server.afterDrop = how;
                server.backAfterMillis = 4000;
                long sound = FFaudioEngine.output().soundFrames;
                int handle = FFaudioEngine.play(server.url("short.wav"));
                assertEquals("short loss " + how, FFaudioEngine.END_FINISHED,
                        awaitEnded(handle, 60).reason);
                sleep(200);
                FFaudioEngine.Output output = FFaudioEngine.output();
                assertEquals(20, (double) (output.soundFrames - sound) / output.sampleRate, 0.4);
            }
        }
    }

    @Test
    public void aStalledConnectionIsAskedForAgain() throws IOException {
        try (Server server = new Server(tone("stuck.wav", 8))) {
            server.stallAfter = 2L * RATE * 4;
            server.stallOnce = true;
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = FFaudioEngine.play(server.url("stuck.wav"));
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 40).reason);
            assertTrue("no second request " + server.ranges, server.ranges.size() > 1);
        }
    }

    @Test
    public void aSeekOrStopWhileTheServerIsGoneEndsInTime() throws IOException {
        File song = tone("during.wav", 60);
        start(FFaudioEngine.DEVICE_CHANNELS);
        try (Server server = new Server(song)) {
            server.dropAfter = 8L * RATE * 4; // enough to be audible before the loss
            server.afterDrop = 502;
            long began = System.nanoTime();
            int handle = FFaudioEngine.play(server.url("during.wav"));
            awaitStarted(handle);
            sleep(3000);
            assertEquals(0, FFaudioEngine.seek(50));
            FFaudioEngine.Event ended = awaitEnded(handle, 35);
            Log.i(TAG, "seek during a loss: reported after " + since(began) + " s");
            assertEquals(FFaudioEngine.END_ERROR, ended.reason);
        }
        try (Server server = new Server(song)) {
            server.stallAfter = 8L * RATE * 4;
            int handle = FFaudioEngine.play(server.url("during.wav"));
            awaitStarted(handle);
            sleep(3000);
            long began = System.nanoTime();
            assertEquals(0, FFaudioEngine.seek(50));
            FFaudioEngine.Event ended = awaitEnded(handle, 45);
            Log.i(TAG, "seek into silence: reported after " + since(began) + " s");
            assertEquals(FFaudioEngine.END_ERROR, ended.reason);
        }
        try (Server server = new Server(song)) {
            server.dropAfter = 8L * RATE * 4;
            server.afterDrop = Server.CLOSED;
            int handle = FFaudioEngine.play(server.url("during.wav"));
            awaitStarted(handle);
            sleep(3000);
            long began = System.nanoTime();
            assertEquals(0, FFaudioEngine.stop());
            assertTrue("stop waits " + since(began), since(began) < 0.5);
            assertEquals(FFaudioEngine.END_SKIPPED, awaitEnded(handle, 3).reason);
        }
    }

    @Test
    public void aQueuedSongOnADeadServerFailsInTimeAndLeavesTheCurrentOneAlone()
            throws IOException {
        File current = tone("current.wav", 25);
        try (Server server = new Server(tone("dead.wav", 5))) {
            server.dropped = true;
            server.afterDrop = 502;
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = play(current);
            int queued = FFaudioEngine.queue(server.url("dead.wav"));
            assertEquals(FFaudioEngine.END_ERROR, awaitEnded(queued, 20).reason);
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 30).reason);
        }
    }

    /** The relay retries a station itself for 15 s, feeding the same response, and then ends it. */
    @Test
    public void aStationThroughTheRelayIsReportedSoonAfterTheRelayGivesUp() throws IOException {
        File song = tone("relay.wav", 30);
        File live = new File(dir, "0123456789abcdef0123456789abcdef/live.wav");
        assertTrue(live.getParentFile().mkdirs());
        Files.copy(song.toPath(), live.toPath());
        String name = "0123456789abcdef0123456789abcdef/live.wav";
        start(FFaudioEngine.DEVICE_CHANNELS);
        try (Server server = new Server(song)) {
            server.noLength = true;
            server.silentFor = 15_000;
            server.silentAfter = 2L * RATE * 4;
            long began = System.nanoTime();
            int handle = FFaudioEngine.play(server.url(name));
            awaitEnded(handle, 22);
            double after = since(began);
            Log.i(TAG, "relay gave up at 15 s: told after " + after + " s");
            assertTrue("told before the relay gave up " + after, after > 14.5);
            assertEquals(1, server.ranges.size());
        }
        // Its station is down from the start: the relay answers 502 once it has given up.
        try (Server server = new Server(song)) {
            server.dropped = true;
            server.afterDrop = 502;
            lost("relay answers 502", server, name, 8);
            assertEquals(1, server.ranges.size());
        }
    }

    @Test
    public void aLiveHlsStreamWhoseServerGoesAwayOrSilentIsReportedInTime() throws IOException {
        File playlist = hls("moving", 8);
        String live = new String(Files.readAllBytes(playlist.toPath()), StandardCharsets.UTF_8)
                .replace("#EXT-X-ENDLIST", "").replace("#EXT-X-PLAYLIST-TYPE:VOD", "");
        Files.write(playlist.toPath(), live.getBytes(StandardCharsets.UTF_8));
        start(FFaudioEngine.DEVICE_CHANNELS);
        for (boolean silent : new boolean[] {false, true}) {
            try (Server server = new Server(playlist)) {
                int handle = FFaudioEngine.play(server.url("moving.m3u8"));
                awaitStarted(handle);
                sleep(3000);
                if (silent) server.stallAfter = 0;
                else server.close();
                long began = System.nanoTime();
                FFaudioEngine.Event ended = awaitEnded(handle, 60);
                Log.i(TAG, "live HLS " + (silent ? "silent" : "gone") + ": reported after "
                        + since(began) + " s");
                assertEquals(FFaudioEngine.END_ERROR, ended.reason);
            }
        }
    }

    @Test
    public void anHlsStreamWithSegmentsLostInTheMiddleIsAnError() throws IOException {
        File playlist = hls("holed", 12);
        assertTrue(new File(dir, "holed2.ts").delete());
        assertTrue(new File(dir, "holed3.ts").delete());
        try (Server server = new Server(playlist)) {
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = FFaudioEngine.play(server.url("holed.m3u8"));
            assertEquals(FFaudioEngine.END_ERROR, awaitEnded(handle, 40).reason);
        }
    }

    @Test
    public void anHlsSegmentThatOpensOnALaterTryIsNotLost() throws IOException {
        File playlist = hls("again", 12);
        try (Server server = new Server(playlist)) {
            server.flaky = "again3.ts"; // FFmpeg asks for the next segment ahead, and asks again
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = FFaudioEngine.play(server.url("again.m3u8"));
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 40).reason);
        }
    }

    @Test
    public void aKeyThatComesLateStillLeavesItsSegmentLost() throws IOException {
        File key = new File(dir, "enc.key");
        Files.write(key.toPath(), new byte[16]);
        File info = new File(dir, "enc.info");
        Files.write(info.toPath(), ("enc.key\n" + key.getPath() + "\n")
                .getBytes(StandardCharsets.UTF_8));
        File playlist = new File(dir, "enc.m3u8");
        Fixtures.ffmpeg("-y", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
                "-t", "12", "-c:a", "aac", "-f", "hls", "-hls_time", "2",
                "-hls_playlist_type", "vod", "-hls_key_info_file", info.getPath(),
                playlist.getPath());
        try (Server server = new Server(playlist)) {
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = FFaudioEngine.play(server.url("enc.m3u8"));
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 40).reason);

            for (boolean lengthless : new boolean[] {false, true}) {
                server.chunked = lengthless;
                server.flaky = "enc.key"; // the first segment cannot be read without it
                handle = FFaudioEngine.play(server.url("enc.m3u8"));
                assertEquals(FFaudioEngine.END_ERROR, awaitEnded(handle, 40).reason);
            }
        }
    }

    @Test
    public void onlyThePlayedHlsVariantMustBeComplete() throws IOException {
        hls("first", 12);
        hls("second", 40);
        File master = new File(dir, "master.m3u8");
        Files.write(master.toPath(), ("#EXTM3U\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=140000,CODECS=\"mp4a.40.2\"\nfirst.m3u8\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=141000,CODECS=\"mp4a.40.2\"\nsecond.m3u8\n")
                .getBytes(StandardCharsets.US_ASCII));
        for (int i = 0; i < 17; i++) assertTrue(new File(dir, "second" + i + ".ts").delete());
        try (Server server = new Server(master)) {
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = FFaudioEngine.play(server.url("master.m3u8"));
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 40).reason);

            assertTrue(new File(dir, "second.m3u8").delete()); // a dead backup variant
            handle = FFaudioEngine.play(server.url("master.m3u8"));
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 40).reason);

            assertTrue(new File(dir, "first3.ts").delete());
            handle = FFaudioEngine.play(server.url("master.m3u8"));
            assertEquals(FFaudioEngine.END_ERROR, awaitEnded(handle, 40).reason);
        }
    }

    @Test
    public void aStallBeforeTheFormatIsKnownIsNotAnUnsupportedFormat() throws IOException {
        File song = Fixtures.sine(dir, "stall.aac", 48000, 2, 12, "-c:a", "aac");
        File junk = new File(dir, "junk.m4a");
        byte[] noise = new byte[32 * 1024];
        new java.util.Random(1).nextBytes(noise);
        Files.write(junk.toPath(), noise);
        start(FFaudioEngine.DEVICE_CHANNELS);
        try (Server server = new Server(song)) {
            int handle = FFaudioEngine.play(server.url("junk.m4a"));
            assertEquals("a format", -11, awaitEnded(handle, 20).error);
            server.stallAfter = 5000;
            handle = FFaudioEngine.play(server.url("stall.aac"));
            assertEquals("the network", -9, awaitEnded(handle, 25).error);
        }
    }

    // ---- HLS segments, cut connections and hostile playlists ----

    /** Plays to the end and returns the seconds of sound that reached the output. */
    private double heard(Server server, String name, int reason, double limit) {
        long sound = FFaudioEngine.output().soundFrames;
        int handle = FFaudioEngine.play(server.url(name));
        FFaudioEngine.Event ended = awaitEnded(handle, limit);
        sleep(200);
        FFaudioEngine.Output output = FFaudioEngine.output();
        double seconds = (double) (output.soundFrames - sound) / output.sampleRate;
        Log.i(TAG, name + ": reason=" + ended.reason + " error=" + ended.error
                + " heard " + seconds);
        assertEquals(name, reason, ended.reason);
        return seconds;
    }

    /** The playlist of hls(), with its segments renamed to carry no extension. */
    private File extensionless(String name, int seconds) throws IOException {
        File playlist = hls(name, seconds);
        String text = read(playlist);
        for (int i = 0; new File(dir, name + i + ".ts").isFile(); i++) {
            assertTrue(new File(dir, name + i + ".ts").renameTo(new File(dir, name + i)));
            text = text.replace(name + i + ".ts", name + i);
        }
        return write(playlist.getName(), text);
    }

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private File write(String name, String text) throws IOException {
        File file = new File(dir, name);
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    /** An AES-128 encrypted playlist, with its key in enc.key. */
    private File encrypted(int seconds, String... more) throws IOException {
        byte[] bytes = new byte[16];
        new java.util.Random(7).nextBytes(bytes);
        File key = new File(dir, "enc.key");
        Files.write(key.toPath(), bytes);
        File info = write("enc.info", "enc.key\n" + key.getPath() + "\n");
        File playlist = new File(dir, "enc.m3u8");
        List<String> command = new ArrayList<>(java.util.Arrays.asList(
                "-y", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
                "-t", String.valueOf(seconds), "-c:a", "aac", "-f", "hls", "-hls_time", "2",
                "-hls_playlist_type", "vod", "-hls_key_info_file", info.getPath()));
        command.addAll(java.util.Arrays.asList(more));
        command.add(playlist.getPath());
        Fixtures.ffmpeg(command.toArray(new String[0]));
        return playlist;
    }

    @Test
    public void extensionlessSegmentsPlayInFull() throws IOException {
        try (Server server = new Server(extensionless("bare", 12))) {
            start(FFaudioEngine.DEVICE_CHANNELS);
            assertEquals(12, heard(server, "bare.m3u8", FFaudioEngine.END_FINISHED, 30), 0.3);
        }
    }

    @Test
    public void aLongHlsPlaylistPlaysFromItsStartToItsEnd() throws IOException {
        try (Server server = new Server(extensionless("long", 180))) {
            start(FFaudioEngine.DEVICE_CHANNELS);
            assertEquals(180, heard(server, "long.m3u8", FFaudioEngine.END_FINISHED, 200), 0.6);
        }
    }

    @Test
    public void aConnectionDroppedInsideASegmentLosesNoAudio() throws IOException {
        File plain = extensionless("part", 12);
        encrypted(12);
        start(FFaudioEngine.DEVICE_CHANNELS);
        for (String[] cut : new String[][] {{plain.getName(), "part1"}, {"enc.m3u8", "enc1.ts"}}) {
            try (Server server = new Server(plain)) {
                server.cut = cut[1];
                assertEquals(cut[1], 12,
                        heard(server, cut[0], FFaudioEngine.END_FINISHED, 40), 0.3);
                assertTrue("never cut", server.cut == null);
            }
        }
    }

    @Test
    public void aDropHealsOrIsAnErrorWithoutAcceptRanges() throws IOException {
        File plain = extensionless("bare", 12);
        encrypted(12);
        start(FFaudioEngine.DEVICE_CHANNELS);
        String[][] cuts = {{plain.getName(), "bare1"}, {"enc.m3u8", "enc1.ts"}, {"enc.m3u8", "enc.key"}};
        for (boolean deaf : new boolean[] {false, true}) {
            for (String[] cut : cuts) {
                try (Server server = new Server(plain)) {
                    server.noAcceptRanges = true;
                    server.ignoreRange = deaf;
                    server.cut = cut[1];
                    // A server that starts every answer at the beginning cannot be resumed.
                    double heard = heard(server, cut[0],
                            deaf ? FFaudioEngine.END_ERROR : FFaudioEngine.END_FINISHED, 80);
                    assertTrue("repeated " + heard, heard < 12.3);
                    if (!deaf) assertEquals(cut[1], 12, heard, 0.3);
                    assertTrue("never cut", server.cut == null);
                }
            }
        }
    }

    @Test
    public void aByteRangeThatCannotBeFinishedIsAnError() throws IOException {
        File clear = new File(dir, "range.m3u8");
        Fixtures.ffmpeg("-y", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
                "-t", "12", "-c:a", "aac", "-f", "hls", "-hls_time", "2",
                "-hls_playlist_type", "vod", "-hls_flags", "single_file", clear.getPath());
        File secret = encrypted(12, "-hls_flags", "single_file");
        start(FFaudioEngine.DEVICE_CHANNELS);
        for (File playlist : new File[] {clear, secret}) {
            try (Server server = new Server(playlist)) {
                assertEquals(playlist.getName(), 12,
                        heard(server, playlist.getName(), FFaudioEngine.END_FINISHED, 40), 0.3);
            }
            String[] range = read(playlist).split("#EXT-X-BYTERANGE:")[3].split("\\s")[0].split("@");
            try (Server server = new Server(playlist)) {
                server.holeFrom = Long.parseLong(range[1]) + Long.parseLong(range[0]) / 2;
                server.holeTo = Long.parseLong(range[1]) + Long.parseLong(range[0]);
                heard(server, playlist.getName(), FFaudioEngine.END_ERROR, 80);
            }
        }
    }

    @Test
    public void aSegmentThatCannotBeFinishedIsAnError() throws IOException {
        File playlist = extensionless("short", 12);
        start(FFaudioEngine.DEVICE_CHANNELS);
        try (Server server = new Server(playlist)) {
            server.cut = "short1";
            server.goneAfterCut = true;
            heard(server, "short.m3u8", FFaudioEngine.END_ERROR, 40);
        }
    }

    @Test
    public void seekPauseAndStopWhileASegmentIsAskedForAgain() throws IOException {
        File playlist = extensionless("wait", 40);
        start(FFaudioEngine.DEVICE_CHANNELS);
        for (String what : new String[] {"stop", "pause", "seek"}) {
            try (Server server = new Server(playlist)) {
                server.cut = "wait1";
                server.goneAfterCut = true;
                int handle = FFaudioEngine.play(server.url("wait.m3u8"));
                await("the cut", 10, () -> server.cut == null);
                sleep(500);
                long began = System.nanoTime();
                if (what.equals("stop")) {
                    assertEquals(0, FFaudioEngine.stop());
                    assertTrue("stop waits " + since(began), since(began) < 0.5);
                    assertEquals(FFaudioEngine.END_SKIPPED, awaitEnded(handle, 3).reason);
                    continue;
                }
                if (what.equals("pause")) {
                    assertEquals(0, FFaudioEngine.pause(true));
                    sleep(8000);
                    assertEquals(0, FFaudioEngine.pause(false));
                } else {
                    assertEquals(0, FFaudioEngine.seek(30));
                }
                assertTrue(what + " waits", since(began) < 9);
                FFaudioEngine.Event ended = awaitEnded(handle, 60);
                Log.i(TAG, what + " during a segment retry: ended after " + since(began));
                assertEquals(what, FFaudioEngine.END_ERROR, ended.reason);
            }
        }
    }

    @Test
    public void aDeadBackupVariantWithoutAnExtensionIsNoError() throws IOException {
        File played = hls("main", 12);
        assertTrue(played.renameTo(new File(dir, "main")));
        File master = write("backup.m3u8", "#EXTM3U\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=140000,CODECS=\"mp4a.40.2\"\nmain\n"
                + "#EXT-X-STREAM-INF:BANDWIDTH=141000,CODECS=\"mp4a.40.2\"\ndead\n");
        try (Server server = new Server(master)) {
            start(FFaudioEngine.DEVICE_CHANNELS);
            assertEquals(12, heard(server, "backup.m3u8", FFaudioEngine.END_FINISHED, 40), 0.3);
        }
    }

    @Test
    public void aKeyOfTheWrongLengthDoesNotHideALostSegment() throws IOException {
        File playlist = encrypted(12);
        start(FFaudioEngine.DEVICE_CHANNELS);
        for (int length : new int[] {56, 8}) {
            try (Server server = new Server(playlist)) {
                if (length > 16) server.flaky = "enc.key";
                server.resized = "enc.key";
                server.resizedTo = length;
                heard(server, "enc.m3u8", FFaudioEngine.END_ERROR, 40);
            }
        }
    }

    /** Every file a hostile playlist names holds audio, so opening one of them would be heard. */
    @Test
    public void aRemotePlaylistCannotReachLocalFilesOrOtherProtocols() throws IOException {
        String secret = hls("secret", 4).getPath().replace(".m3u8", "0.ts");
        String clear = read(encrypted(4));
        String mapped = new File(dir, "map.m3u8").getPath();
        Fixtures.ffmpeg("-y", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
                "-t", "4", "-c:a", "aac", "-f", "hls", "-hls_time", "2",
                "-hls_playlist_type", "vod", "-hls_segment_type", "fmp4",
                "-hls_fmp4_init_filename", "map.init", mapped);
        String fmp4 = read(new File(mapped));
        String[] addresses = {
            "file://" + secret,
            "file:" + secret,
            "content://media/external/audio/media/1",
            "data:video/mp2t;base64," + java.util.Base64.getEncoder().encodeToString(
                    Files.readAllBytes(new File(secret).toPath())),
            "concat:" + secret + "|" + secret,
            "subfile,,start,0,end,0,,:" + secret,
            "crypto:" + secret,
            "crypto+file:" + secret,
            "pipe:0",
            "moved",
        };
        String head = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n";
        File playlist = write("hostile.m3u8", head);
        start(FFaudioEngine.DEVICE_CHANNELS);
        try (Server server = new Server(playlist)) {
            server.redirectTo = "file://" + secret;
            for (String address : addresses) {
                String[] hostile = {
                    head + "#EXTINF:4,\n" + address + "\n#EXT-X-ENDLIST\n",
                    clear.replace("URI=\"enc.key\"", "URI=\"" + address + "\""),
                    fmp4.replace("URI=\"map.init\"", "URI=\"" + address + "\""),
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=140000\n" + address + "\n",
                };
                for (int kind = 0; kind < hostile.length; kind++) {
                    write("hostile.m3u8", hostile[kind]);
                    Log.i(TAG, "hostile " + kind + " " + address.split("[;,]")[0]);
                    assertEquals(address, 0,
                            heard(server, "hostile.m3u8", FFaudioEngine.END_ERROR, 40), 0.1);
                }
            }
        }
    }

    @Test
    public void anM4aWhoseIndexCannotBeAskedForIsNotAnUnsupportedFormat() throws IOException {
        File song = Fixtures.sine(dir, "tail.m4a", 48000, 2, 180, "-c:a", "aac");
        try (Server server = new Server(song)) {
            server.noRanges = true;
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = FFaudioEngine.play(server.url("tail.m4a"));
            assertEquals("the network", -9, awaitEnded(handle, 40).error);
        }
    }

    // ---- sources replaced, ends, call route, logs ----

    @Test
    public void seekingNearTheEndOfFlacDrainsAndCanPlayAgain() {
        start(FFaudioEngine.DEVICE_CHANNELS);
        File flac = Fixtures.sine(dir, "near.flac", 44100, 2, 6, "-c:a", "flac");
        for (int round = 0; round < 3; round++) {
            int handle = play(flac);
            awaitStarted(handle);
            assertEquals(0, FFaudioEngine.seek(5.8));
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 5).reason);
        }
    }

    @Test
    public void setupPlayAndReleaseLeaveAnExistingCallRouteAlone() throws IOException {
        AudioManager manager = context.getSystemService(AudioManager.class);
        int mode = manager.getMode();
        boolean speaker = manager.isSpeakerphoneOn();
        File file = tone("call.wav", 2);
        try {
            manager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            manager.setSpeakerphoneOn(true);
            await("speakerphone", 3, manager::isSpeakerphoneOn);

            start(FFaudioEngine.DEVICE_CHANNELS);
            assertRoute(manager);
            int handle = play(file);
            awaitStarted(handle);
            assertEquals(0, FFaudioEngine.seek(1));
            assertRoute(manager);
            assertEquals(0, FFaudioEngine.shutdown());
            sleep(300);
            assertRoute(manager);
        } finally {
            manager.setSpeakerphoneOn(speaker);
            manager.setMode(mode);
        }
    }

    private static void assertRoute(AudioManager manager) {
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, manager.getMode());
        assertTrue("speakerphone", manager.isSpeakerphoneOn());
    }

    @Test
    public void logsAndErrorsNameNoPathOrAddress() throws IOException {
        String secret = "private-" + UUID.randomUUID();
        File good = tone(secret + ".wav", 0.5);
        File cut = cut(Fixtures.sine(dir, secret + ".mp3", 44100, 2, 4, "-c:a", "libmp3lame"));
        File bad = new File(dir, secret + ".flac");
        Files.write(bad.toPath(), new byte[32 * 1024]);
        try (Server server = new Server(good)) {
            String mark = "logs-from-" + UUID.randomUUID();
            Log.i(TAG, mark);
            start(FFaudioEngine.DEVICE_CHANNELS);
            int tried = 0;
            for (String source : new String[] {
                    good.getPath(), cut.getPath(), bad.getPath(),
                    new File(dir, secret + "-missing.flac").getPath(),
                    server.url(secret + ".wav"), server.url(secret + "-gone.wav"),
                    "fdsource:99999"}) {
                int handle = FFaudioEngine.play(source);
                // Some are refused at once, the others end with an error event.
                Log.i(TAG, "source " + (++tried) + " gave " + (handle > 0 ? "a handle" : handle));
                if (handle > 0) awaitEnded(handle, 20);
            }
            assertTrue(FFaudioEngine.decode(bad.getPath()) <= 0);
            assertEquals(0, FFaudioEngine.shutdown());
            sleep(500);
            java.lang.Process logcat = Runtime.getRuntime().exec(
                    new String[] {"logcat", "-d", "--pid=" + Process.myPid()});
            boolean after = false;
            int lines = 0;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    logcat.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = reader.readLine()) != null; ) {
                    if (line.contains(mark)) after = true;
                    else if (after) {
                        lines++;
                        assertTrue("a log line names the source: "
                                + line.replace(secret, "<name>"), !line.contains(secret));
                    }
                }
            }
            assertTrue("log not read", after);
            Log.i(TAG, "checked " + lines + " log lines");
        }
    }

    // ---- Hi-Res and DSD ----

    @Test
    public void hiResPcmRendersItsOwnSamplesAndPlaysOnTheDevice() throws IOException {
        int[][] formats = {{24, 96000}, {24, 192000}, {32, 96000}};
        for (int[] format : formats) {
            int bits = format[0];
            int rate = format[1];
            long max = (1L << (bits - 1)) - 1;
            long[] values = {0, 1, -1, max, -max - 1, max / 3, -max / 7, 0x1235};
            int[] samples = new int[rate / 4 * 2];
            for (int i = 0; i < samples.length; i++) samples[i] = (int) values[i % values.length];
            File file = Fixtures.wav(dir, bits + "-" + rate + ".wav", rate, 2, bits, samples);

            start(FFaudioEngine.OFFLINE);
            float[] mix = render(file, 2, rate);
            assertEquals(samples.length, mix.length);
            for (int i = 0; i < samples.length; i++) {
                float expected = (float) (samples[i] / (double) (max + 1));
                assertEquals(bits + " bit sample " + i, expected, mix[i], Math.ulp(expected));
            }
            assertEquals(0, FFaudioEngine.shutdown());

            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = play(file);
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 8).reason);
            Log.i(TAG, bits + " bit song " + rate + " Hz, stream "
                    + FFaudioEngine.output().sampleRate + " Hz");
            assertEquals(0, FFaudioEngine.shutdown());
        }
    }

    @Test
    public void dsdRendersItsDurationAndEachToneOnItsChannel() throws IOException {
        start(FFaudioEngine.OFFLINE);
        for (int factor : new int[] {1, 2, 4, 8}) {
            for (int channels = 1; channels <= 2; channels++) {
                File file = dsf("tone" + factor + "-" + channels + ".dsf",
                        DSD64 * factor, channels, 1);
                assertTones(file, channels, DSD64 * factor, dsfSamples(DSD64 * factor, 1));
            }
        }
        assertTones(dff("tone.dff", DSD64, 1, "DSD "), 2, DSD64, DSD64);
    }

    private void assertTones(File file, int channels, int rate, long samples) {
        float[] mix = render(file, channels, RATE);
        int frames = mix.length / channels;
        assertEquals(file.getName() + " frames", samples * (double) RATE / rate, frames, 1);
        for (int channel = 0; channel < channels; channel++) {
            double own = level(mix, channels, channel, 1000 * (channel + 1));
            double other = level(mix, channels, channel, 1000 * (2 - channel));
            double decibels = 20 * Math.log10(own / 0.5);
            Log.i(TAG, file.getName() + " channel " + channel + " level " + decibels
                    + " dB, other tone " + other);
            assertEquals(file.getName() + " channel " + channel, 0, decibels, 0.1);
            assertTrue(file.getName() + " other tone " + other, other < 0.001);
        }
    }

    @Test
    public void dsdInWavPackHasItsLengthAndSound() throws IOException {
        File file = new File(dir, "dsd-pattern.wv");
        try (InputStream in = InstrumentationRegistry.getInstrumentation().getContext()
                .getAssets().open("dsd-pattern.wv")) {
            Files.copy(in, file.toPath());
        }
        start(FFaudioEngine.OFFLINE);
        float[] mix = render(file, 2, RATE);
        assertEquals(2229, mix.length / 2, 1);
        float peak = 0;
        for (float value : mix) peak = Math.max(peak, Math.abs(value));
        assertTrue("silent", peak > 0.001f);
    }

    @Test
    public void dsdPlaysPausesAndSeeksOnTheDevice() throws IOException {
        File file = dsf("transport.dsf", DSD64, 2, 6);
        start(FFaudioEngine.DEVICE_CHANNELS);
        int handle = play(file);
        awaitStarted(handle);
        assertEquals(6, FFaudioEngine.status().duration, 0.05);
        assertEquals(0, FFaudioEngine.pause(true));
        await("paused", 2, () -> FFaudioEngine.status().paused);
        sleep(300);
        double paused = FFaudioEngine.status().position;
        sleep(300);
        assertEquals(paused, FFaudioEngine.status().position, 0.001);
        assertEquals(0, FFaudioEngine.pause(false));
        assertEquals(0, FFaudioEngine.seek(3));
        await("seek", 4, () -> FFaudioEngine.status().position > 3.1);
        assertEquals(0, FFaudioEngine.seek(5.7));
        assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 5).reason);
    }

    @Test
    public void dsdRatesPlayThroughWithTheShortfallCounted() throws IOException {
        for (int factor : new int[] {1, 2, 4, 8}) {
            File file = dsf("load" + factor + ".dsf", DSD64 * factor, 2, 8);
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = play(file);
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 40).reason);
            FFaudioEngine.Output output = FFaudioEngine.output();
            Log.i(TAG, "DSD" + 64 * factor + " shortfall=" + output.shortfallFrames + " start="
                    + output.startFrames + " underruns=" + output.underruns + " rate="
                    + output.sampleRate);
            // DSD512 is measured only; a shortfall there goes to the owner.
            if (factor < 8) assertEquals("DSD" + 64 * factor, 0, output.shortfallFrames);
            assertEquals(0, FFaudioEngine.shutdown());
            file.delete();
        }
    }

    @Test
    public void cutDsdAndCompressedDffEndAndTheQueueGoesOn() throws IOException {
        start(FFaudioEngine.DEVICE_CHANNELS);
        File good = tone("good.wav", 0.5);
        File cut = cut(dsf("cut.dsf", DSD64, 2, 4));
        File dst = dff("dst.dff", DSD64, 1, "DST ");
        for (File source : new File[] {cut, dst}) {
            int handle = play(source);
            int next = FFaudioEngine.queue(good.getPath());
            FFaudioEngine.Event ended = awaitEnded(handle, 12);
            Log.i(TAG, source.getName() + " reason=" + ended.reason + " error=" + ended.error);
            assertEquals(source.getName() + " queue", FFaudioEngine.END_FINISHED,
                    awaitEnded(next, 8).reason);
        }
    }

    @Test
    public void aCompleteStreamWithAGuessedLengthEndsAsFinished() throws IOException {
        // VBR MP3 without a Xing header: FFmpeg guesses the length from the quiet first frames.
        File song = new File(dir, "guessed.mp3");
        Fixtures.ffmpeg("-y", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=stereo",
                "-f", "lavfi", "-i", "anoisesrc=r=44100:a=0.5", "-filter_complex",
                "[0]atrim=duration=6[a];[1]atrim=duration=12,aformat=channel_layouts=stereo[b];"
                        + "[a][b]concat=n=2:v=0:a=1",
                "-c:a", "libmp3lame", "-q:a", "2", "-write_xing", "0", "-id3v2_version", "0",
                song.getPath());
        try (Server server = new Server(song)) {
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = FFaudioEngine.play(server.url(song.getName()));
            awaitStarted(handle);
            double guessed = FFaudioEngine.status().duration;
            FFaudioEngine.Event ended = awaitEnded(handle, 40);
            Log.i(TAG, "guessed length " + guessed + " reason=" + ended.reason
                    + " error=" + ended.error);
            assertTrue("length not overestimated: " + guessed, guessed > 30);
            assertEquals(FFaudioEngine.END_FINISHED, ended.reason);
        }
    }

    @Test
    public void aLostStreamIsAnErrorAlsoWithTheNextSongQueued() throws IOException {
        File next = tone("after.wav", 0.5);
        try (Server server = new Server(tone("lost.wav", 20))) {
            server.dropAfter = 2L * RATE * 4;
            server.goneAfterDrop = true;
            start(FFaudioEngine.DEVICE_CHANNELS);
            int handle = FFaudioEngine.play(server.url("lost.wav"));
            int queued = FFaudioEngine.queue(next.getPath());
            FFaudioEngine.Event ended = awaitEnded(handle, 150);
            Log.i(TAG, "lost with a queue: reason=" + ended.reason + " error=" + ended.error);
            assertEquals(FFaudioEngine.END_ERROR, ended.reason);
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(queued, 10).reason);
        }
    }

    @Test
    public void onlyACutFileIsReportedAsTruncatedWhateverItsPath() throws IOException {
        start(FFaudioEngine.DEVICE_CHANNELS);
        File garbage = new File(dir, "before its declared length.flac");
        Files.write(garbage.toPath(), new byte[32 * 1024]);
        int handle = play(garbage);
        assertTrue(awaitEnded(handle, 12).error != FFaudioEngine.ERROR_TRUNCATED);

        // FFaudio keeps 255 characters of its message, which begins with the path: a path of 230
        // characters leaves only the start of what it says.
        StringBuilder name = new StringBuilder();
        while (dir.getPath().length() + 1 + name.length() + 4 < 230) name.append('x');
        File cut = cut(Fixtures.sine(dir, name + ".mp3", 44100, 2, 4, "-c:a", "libmp3lame"));
        FFaudioEngine.Event ended = awaitEnded(play(cut), 12);
        assertEquals(FFaudioEngine.END_ERROR, ended.reason);
        assertEquals(FFaudioEngine.ERROR_TRUNCATED, ended.error);

        // A path longer than the whole message.
        File deep = new File(dir, name.substring(0, 80) + "/" + name.substring(0, 80));
        assertTrue(deep.mkdirs());
        File deepCut = cut(Fixtures.sine(deep, name.substring(0, 80) + ".mp3", 44100, 2, 4,
                "-c:a", "libmp3lame"));
        assertTrue(deepCut.getPath().length() > 260);
        ended = awaitEnded(play(deepCut), 12);
        assertEquals(FFaudioEngine.END_ERROR, ended.reason);
        assertEquals(FFaudioEngine.ERROR_TRUNCATED, ended.error);

        // A read that keeps failing is not a short file: a CAF whose data ends inside a sample
        // frame, with more bytes after it, fails every read there.
        File broken = Fixtures.sine(deep, name.substring(0, 80) + ".caf", 44100, 2, 2,
                "-c:a", "pcm_s16le");
        endCafDataInsideAFrame(broken);
        Files.write(broken.toPath(), new byte[200_000], java.nio.file.StandardOpenOption.APPEND);
        ended = awaitEnded(play(broken), 20);
        assertEquals(FFaudioEngine.END_ERROR, ended.reason);
        assertTrue("error " + ended.error, ended.error != FFaudioEngine.ERROR_TRUNCATED);
    }

    // ---- fixtures ----

    private File hls(String name, int seconds) {
        File playlist = new File(dir, name + ".m3u8");
        Fixtures.ffmpeg("-y", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000",
                "-t", String.valueOf(seconds), "-c:a", "aac", "-f", "hls", "-hls_time", "2",
                "-hls_playlist_type", "vod", playlist.getPath());
        return playlist;
    }

    /* FFmpeg reads 4096 bytes at a time: after twenty of those, half a frame is left. */
    private static void endCafDataInsideAFrame(File file) throws IOException {
        try (RandomAccessFile data = new RandomAccessFile(file, "rw")) {
            data.seek(8); // past the file header: chunks of a four letter name and a 64 bit size
            while (true) {
                byte[] type = new byte[4];
                data.readFully(type);
                long size = data.readLong();
                if (new String(type, StandardCharsets.US_ASCII).equals("data")) {
                    data.seek(data.getFilePointer() - 8);
                    data.writeLong(4 + 20 * 4096 + 2); // the chunk begins with a 4 byte edit count
                    return;
                }
                data.seek(data.getFilePointer() + size);
            }
        }
    }

    private File tone(String name, double seconds) {
        return Fixtures.sine(dir, name, RATE, 2, seconds, "-c:a", "pcm_s16le");
    }

    private static File cut(File file) throws IOException {
        try (RandomAccessFile data = new RandomAccessFile(file, "rw")) {
            data.setLength(data.length() / 2);
        }
        return file;
    }

    /** One bit per sample of a 0.5 sine, by a second order sigma-delta modulator. */
    private static byte[] modulate(int rate, int hertz, int bytes, boolean lowBitFirst) {
        byte[] out = new byte[bytes];
        double first = 0, second = 0, bit = 1;
        double step = 2 * Math.PI * hertz / rate;
        // A rotating phasor, since Math.sin for every one of millions of samples is slow.
        double sin = 0, cos = 1, stepSin = Math.sin(step), stepCos = Math.cos(step);
        for (int i = 0; i < bytes; i++) {
            int value = 0;
            for (int b = 0; b < 8; b++) {
                first += 0.5 * sin - bit;
                second += first - bit;
                bit = second >= 0 ? 1 : -1;
                if (bit > 0) value |= 1 << (lowBitFirst ? b : 7 - b);
                double next = sin * stepCos + cos * stepSin;
                cos = cos * stepCos - sin * stepSin;
                sin = next;
            }
            out[i] = (byte) value;
        }
        return out;
    }

    /** DSF holds blocks of 4096 bytes for each channel in turn. */
    private static long dsfSamples(int rate, double seconds) {
        return (long) (rate * seconds / 32768) * 32768;
    }

    /** 1 kHz on the first channel, 2 kHz on the second. */
    private File dsf(String name, int rate, int channels, double seconds) throws IOException {
        long samples = dsfSamples(rate, seconds);
        int bytes = (int) (samples / 8);
        byte[][] data = new byte[channels][];
        for (int c = 0; c < channels; c++) data[c] = modulate(rate, 1000 * (c + 1), bytes, true);
        long size = (long) bytes * channels;
        ByteBuffer header = ByteBuffer.allocate(92).order(ByteOrder.LITTLE_ENDIAN);
        header.put("DSD ".getBytes()).putLong(28).putLong(92 + size).putLong(0);
        header.put("fmt ".getBytes()).putLong(52).putInt(1).putInt(0);
        header.putInt(channels).putInt(channels).putInt(rate).putInt(1);
        header.putLong(samples).putInt(4096).putInt(0);
        header.put("data".getBytes()).putLong(12 + size);
        File file = new File(dir, name);
        try (OutputStream out = Files.newOutputStream(file.toPath())) {
            out.write(header.array());
            for (int at = 0; at < bytes; at += 4096) {
                for (int c = 0; c < channels; c++) out.write(data[c], at, 4096);
            }
        }
        return file;
    }

    /** Stereo DFF; with compression "DST " the sound is not valid DST. */
    private File dff(String name, int rate, double seconds, String compression)
            throws IOException {
        int bytes = (int) (rate * seconds / 8);
        byte[] left = modulate(rate, 1000, bytes, false);
        byte[] right = modulate(rate, 2000, bytes, false);
        byte[] sound = new byte[bytes * 2];
        for (int i = 0; i < bytes; i++) {
            sound[2 * i] = left[i];
            sound[2 * i + 1] = right[i];
        }
        ByteBuffer out = ByteBuffer.allocate(sound.length + 256);
        out.put("FRM8".getBytes()).putLong(0).put("DSD ".getBytes());
        out.put("FVER".getBytes()).putLong(4).putInt(0x01050000);
        out.put("PROP".getBytes()).putLong(4 + 16 + 22 + 18).put("SND ".getBytes());
        out.put("FS  ".getBytes()).putLong(4).putInt(rate);
        out.put("CHNL".getBytes()).putLong(10).putShort((short) 2)
                .put("SLFTSRGT".getBytes());
        out.put("CMPR".getBytes()).putLong(6).put(compression.getBytes())
                .put((byte) 1).put((byte) ' ');
        out.put(compression.equals("DSD ") ? "DSD ".getBytes() : "DST ".getBytes());
        if (compression.equals("DSD ")) {
            out.putLong(sound.length).put(sound);
        } else {
            int frame = 4096;
            out.putLong(18 + 12 + frame).put("FRTE".getBytes()).putLong(6).putInt(1)
                    .putShort((short) 75);
            out.put("DSTF".getBytes()).putLong(frame).put(sound, 0, frame);
        }
        out.putLong(4, out.position() - 12);
        byte[] data = new byte[out.position()];
        out.flip();
        out.get(data);
        File file = new File(dir, name);
        Files.write(file.toPath(), data);
        return file;
    }

    /** The amplitude of one frequency in the middle half second (Goertzel). */
    private static double level(float[] mix, int channels, int channel, int hertz) {
        int count = RATE / 2;
        int from = (mix.length / channels - count) / 2;
        double coefficient = 2 * Math.cos(2 * Math.PI * hertz / RATE);
        double one = 0, two = 0;
        for (int i = 0; i < count; i++) {
            double next = mix[(from + i) * channels + channel] + coefficient * one - two;
            two = one;
            one = next;
        }
        return Math.sqrt(one * one + two * two - coefficient * one * two) * 2 / count;
    }

    /** The whole file as the offline mix, after {@code start(OFFLINE)}. */
    private float[] render(File file, int channels, int rate) {
        float[] buffer = new float[4096 * channels];
        List<float[]> blocks = new ArrayList<>();
        int total = 0;
        int handle = play(file);
        long deadline = System.nanoTime() + 60_000_000_000L;
        while (event(FFaudioEngine.EVENT_TRACK_ENDED, handle) == null) {
            assertTrue("offline render stalled", System.nanoTime() < deadline);
            int got = FFaudioEngine.renderOffline(buffer, channels, rate);
            assertTrue("render: " + got, got >= 0);
            float[] block = new float[got * channels];
            System.arraycopy(buffer, 0, block, 0, block.length);
            blocks.add(block);
            total += block.length;
            if (got == 0) sleep(5);
        }
        assertEquals(FFaudioEngine.END_FINISHED,
                event(FFaudioEngine.EVENT_TRACK_ENDED, handle).reason);
        float[] mix = new float[total];
        int at = 0;
        for (float[] block : blocks) {
            System.arraycopy(block, 0, mix, at, block.length);
            at += block.length;
        }
        return mix;
    }

    // ---- helpers ----

    private void start(int channels) {
        assertEquals("init", 0, FFaudioEngine.init(channels));
        assertEquals(0, FFaudioEngine.setVolume(channels == FFaudioEngine.OFFLINE ? 1f : 0.2f));
        events.clear();
    }

    private void delete() {
        delete(dir);
    }

    private static void delete(File file) {
        File[] files = file.listFiles();
        if (files != null) for (File child : files) delete(child);
        file.delete();
    }

    private static double since(long nanos) {
        return (System.nanoTime() - nanos) / 1e9;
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
        long began = System.nanoTime();
        while (!condition.holds()) {
            if (since(began) > seconds) fail("Timed out waiting for " + what);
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

    private FFaudioEngine.Event awaitEnded(int handle, double seconds) {
        await("end of track " + handle, seconds,
                () -> event(FFaudioEngine.EVENT_TRACK_ENDED, handle) != null);
        return event(FFaudioEngine.EVENT_TRACK_ENDED, handle);
    }

    private int play(File file) {
        int handle = FFaudioEngine.play(file.getPath());
        assertTrue("play: " + handle, handle > 0);
        return handle;
    }

    private void awaitStarted(int handle) {
        await("track " + handle + " audible", 8,
                () -> event(FFaudioEngine.EVENT_TRACK_STARTED, handle) != null
                        && FFaudioEngine.status().handle == handle);
    }

    /**
     * A loopback file server with range requests, for the files beside the one given. Its faults:
     * stop sending after some bytes of the body, pause once, or close the first response early.
     */
    private static final class Server implements AutoCloseable {
        private final int port;
        private final List<Socket> clients = new ArrayList<>();
        private final File folder;
        /** Where each request's range began. */
        final List<Long> ranges = new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile long stallAfter = -1, pauseAfter = -1, dropAfter = -1, pauseMillis;
        volatile boolean goneAfterDrop, dropped;
        // Responses that do not say how long they are; a station says what it is.
        volatile boolean chunked, noLength, station;
        static final int CLOSED = -1;
        /** After the drop: an HTTP status to answer with, or CLOSED to refuse connections. */
        volatile int afterDrop;
        volatile long backAfterMillis, lostAt;
        /** A stall that only the first response has. */
        volatile boolean stallOnce;
        /** A response that goes silent after some bytes and is ended some time later. */
        volatile long silentAfter, silentFor;
        /** A file that is not there the first time it is asked for. */
        volatile String flaky;
        /** A file whose first response breaks off halfway, and whether it is gone afterwards. */
        volatile String cut;
        volatile boolean goneAfterCut;
        private volatile String gone;
        /** A file that is answered once with this many bytes. */
        volatile String resized;
        volatile int resizedTo;
        /** Where a request for "moved" is redirected. */
        volatile String redirectTo;
        /** Range requests are answered with an error. */
        volatile boolean noRanges;
        /** No response says Accept-Ranges; and every request is answered from the start. */
        volatile boolean noAcceptRanges, ignoreRange;
        /** Bytes of a file that are never sent. */
        volatile long holeFrom = -1, holeTo = -1;
        private volatile ServerSocket listening;
        private volatile boolean shut;

        Server(File file) throws IOException {
            folder = file.getParentFile();
            listening = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
            port = listening.getLocalPort();
            accept(listening);
        }

        private void accept(ServerSocket server) {
            new Thread(() -> {
                try {
                    while (true) {
                        Socket client = server.accept();
                        synchronized (clients) {
                            clients.add(client);
                        }
                        new Thread(() -> serve(client)).start();
                    }
                } catch (IOException closed) {
                    // close(), or a server that went away
                }
            }).start();
        }

        /** Refuses connections, and listens again after backAfterMillis if that is set. */
        private void goAway() throws IOException {
            listening.close();
            if (backAfterMillis == 0) return;
            new Thread(() -> {
                sleep(backAfterMillis);
                try {
                    ServerSocket again = new ServerSocket();
                    again.setReuseAddress(true);
                    again.bind(new java.net.InetSocketAddress("127.0.0.1", port), 8);
                    listening = again;
                    if (shut) again.close();
                    accept(again);
                } catch (IOException taken) {
                    Log.e(TAG, "could not listen again", taken);
                }
            }).start();
        }

        String url(String name) {
            return "http://127.0.0.1:" + port + "/" + name;
        }

        private void serve(Socket client) {
            try {
                BufferedReader in = new BufferedReader(new InputStreamReader(
                        client.getInputStream(), StandardCharsets.US_ASCII));
                String request = in.readLine();
                if (request == null) return;
                long from = 0, to = -1;
                for (String line; (line = in.readLine()) != null && !line.isEmpty(); ) {
                    if (line.toLowerCase(java.util.Locale.ROOT).startsWith("range: bytes=")) {
                        from = Long.parseLong(line.substring(13, line.indexOf('-', 13)));
                        String last = line.substring(line.indexOf('-', 13) + 1).trim();
                        if (!last.isEmpty()) to = Long.parseLong(last) + 1;
                    }
                }
                ranges.add(from);
                if (stallAfter == 0) return; // the socket stays open and silent
                File file = new File(folder, request.split(" ")[1].substring(1));
                OutputStream out = client.getOutputStream();
                boolean lost = dropped && afterDrop > 0
                        && (backAfterMillis == 0 || since(lostAt) * 1000 < backAfterMillis);
                if (redirectTo != null && file.getName().equals("moved")) {
                    out.write(("HTTP/1.1 302 Found\r\nLocation: " + redirectTo
                            + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes());
                    client.close();
                    return;
                }
                boolean notYet = file.getName().equals(flaky);
                if (notYet) flaky = null;
                if (notYet || !file.isFile() || file.getName().equals(gone)
                        || (noRanges && from > 0) || (goneAfterDrop && dropped) || lost) {
                    out.write(("HTTP/1.1 " + (lost ? afterDrop : 404)
                            + " Gone\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes());
                    client.close();
                    return;
                }
                byte[] body = Files.readAllBytes(file.toPath());
                if (file.getName().equals(resized)) {
                    resized = null;
                    body = java.util.Arrays.copyOf(body, resizedTo);
                }
                if (chunked || noLength) {
                    out.write(("HTTP/1.1 200 OK\r\n" + (station ? "icy-name: Test\r\n" : "")
                            + (chunked ? "Transfer-Encoding: chunked\r\n" : "")
                            + "Connection: close\r\n\r\n").getBytes());
                    if (chunked) out.write((Integer.toHexString(body.length) + "\r\n").getBytes());
                    if (silentFor > 0) {
                        out.write(body, 0, (int) silentAfter);
                        out.flush();
                        sleep(silentFor);
                        client.close();
                        return;
                    }
                    out.write(body);
                    if (chunked) out.write("\r\n0\r\n\r\n".getBytes());
                    client.close();
                    return;
                }
                if (ignoreRange) {
                    from = 0;
                    to = -1;
                }
                int start = (int) Math.min(from, body.length);
                int end = to < 0 ? body.length : (int) Math.min(to, body.length);
                if (holeFrom >= 0 && start >= holeFrom && start < holeTo) {
                    out.write(("HTTP/1.1 502 Gone\r\nContent-Length: 0\r\n"
                            + "Connection: close\r\n\r\n").getBytes());
                    client.close();
                    return;
                }
                // Without the header only a part of a file is answered as one.
                boolean partial = start > 0 || end < body.length
                        || (!noAcceptRanges && to >= 0);
                out.write(("HTTP/1.1 " + (partial ? "206 Partial Content" : "200 OK")
                        + (noAcceptRanges ? "" : "\r\nAccept-Ranges: bytes")
                        + "\r\nContent-Length: " + (end - start)
                        + (partial ? "\r\nContent-Range: bytes " + start + "-" + (end - 1)
                                + "/" + body.length : "")
                        + "\r\nConnection: close\r\n\r\n").getBytes());
                if (holeFrom >= 0 && start < holeFrom && holeFrom < end) end = (int) holeFrom;
                boolean stall = stallAfter > 0 && !(stallOnce && ranges.size() > 1);
                if (stall) end = (int) Math.min(end, stallAfter);
                if (dropAfter > 0 && !dropped) end = (int) Math.min(end, dropAfter);
                if (file.getName().equals(cut)) {
                    if (goneAfterCut) gone = cut;
                    end = start + (end - start) / 2;
                    cut = null;
                }
                if (pauseAfter > 0 && start < pauseAfter && pauseAfter < end) {
                    out.write(body, start, (int) pauseAfter - start);
                    out.flush();
                    sleep(pauseMillis);
                    start = (int) pauseAfter;
                }
                if (end > start) out.write(body, start, end - start);
                out.flush();
                if (stall) return;
                boolean first = dropAfter > 0 && !dropped;
                if (first) {
                    lostAt = System.nanoTime();
                    dropped = true;
                    if (afterDrop == CLOSED) goAway();
                }
                client.close();
            } catch (IOException closed) {
                // The engine hung up, or close().
            }
        }

        @Override
        public void close() throws IOException {
            shut = true;
            listening.close();
            synchronized (clients) {
                for (Socket client : clients) client.close();
            }
        }
    }
}
