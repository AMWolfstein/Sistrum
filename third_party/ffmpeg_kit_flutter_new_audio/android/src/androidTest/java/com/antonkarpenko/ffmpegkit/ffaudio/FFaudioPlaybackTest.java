package com.antonkarpenko.ffmpegkit.ffaudio;

import static org.junit.Assert.assertArrayEquals;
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
import java.util.Arrays;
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
        FFaudioEngine.debugRefuseAbove(0);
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

    /**
     * A queued song on a server that is down, never answers, answers 5xx or drops halfway: the
     * current one plays to its end, the queued one ends with an error in time, and a good song
     * plays afterwards.
     */
    @Test
    public void aQueuedSongOnABadNetworkLeavesTheCurrentOneWhole() throws IOException {
        File current = tone("current.wav", 6);
        File remote = tone("remote.wav", 5);
        start(FFaudioEngine.DEVICE_CHANNELS);
        for (String fault : new String[] {"down", "slow", "5xx", "drop"}) {
            try (Server server = new Server(remote)) {
                if (fault.equals("down")) server.close();
                if (fault.equals("slow")) server.stallAfter = 0;
                if (fault.equals("5xx")) {
                    server.dropped = true;
                    server.afterDrop = 502;
                }
                if (fault.equals("drop")) {
                    server.dropAfter = 2L * RATE * 4;
                    server.afterDrop = Server.CLOSED;
                }
                int handle = play(current);
                awaitStarted(handle);
                long began = System.nanoTime();
                int queued = FFaudioEngine.queue(server.url("remote.wav"));
                assertTrue(fault + " queue: " + queued, queued > 0);
                assertEquals(fault, FFaudioEngine.END_FINISHED, awaitEnded(handle, 12).reason);
                assertTrue(fault + " current cut at " + since(began), since(began) > 5.5);
                assertEquals(fault, FFaudioEngine.END_ERROR, awaitEnded(queued, 35).reason);
                Log.i(TAG, "queued song, network " + fault + ": told after " + since(began)
                        + " s");
                int after = play(current);
                awaitStarted(after);
                assertEquals(0, FFaudioEngine.stop());
                awaitEnded(after, 3);
            }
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

    /** What the app's relay answers when a server without byte ranges states no length. */
    @Test
    public void aSegmentIsGoneOnWithAPartThatStatesNoLength() throws IOException {
        File plain = extensionless("part", 12);
        start(FFaudioEngine.DEVICE_CHANNELS);
        try (Server server = new Server(plain)) {
            server.noAcceptRanges = true;
            server.partsWithoutLength = true;
            server.cut = "part1";
            assertEquals(12, heard(server, plain.getName(), FFaudioEngine.END_FINISHED, 60), 0.3);
            assertTrue("never cut", server.cut == null);
            assertTrue("never asked for the rest: " + server.ranges,
                    server.ranges.stream().anyMatch(from -> from > 0));
        }
    }

    @Test
    public void aSegmentWithoutALengthIsNoStationWhateverItsHeadersSay() throws IOException {
        File playlist = extensionless("open", 12);
        start(FFaudioEngine.DEVICE_CHANNELS);
        for (boolean chunked : new boolean[] {true, false}) {
            for (boolean icy : new boolean[] {false, true}) {
                String kind = (chunked ? "chunked" : "closed") + (icy ? " with Icy headers" : "");
                try (Server server = new Server(playlist)) {
                    server.segmentsWithoutLength = true;
                    server.chunked = chunked;
                    server.station = icy;
                    assertEquals(kind, 12,
                            heard(server, "open.m3u8", FFaudioEngine.END_FINISHED, 40), 0.3);
                }
                // FFmpeg reports every end of such a body alike: a cut is not known, but
                // nothing may be asked for again and heard twice.
                try (Server server = new Server(playlist)) {
                    server.segmentsWithoutLength = true;
                    server.chunked = chunked;
                    server.station = icy;
                    server.cut = "open1";
                    double heard = heard(server, "open.m3u8", FFaudioEngine.END_FINISHED, 40);
                    assertTrue(kind + " cut, heard " + heard, heard < 12.3);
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

    // ---- gapless ----

    @Test
    public void aQueuedSongJoinsOnItsFirstSampleAlsoWhenQueuedLate() throws IOException {
        start(FFaudioEngine.OFFLINE);
        for (int rate : new int[] {44100, 96000}) {
            for (int channels = 1; channels <= 2; channels++) {
                String name = rate + "-" + channels;
                File wav = Fixtures.sine(dir, name + ".wav", rate, channels, 1.5,
                        "-c:a", "pcm_s16le");
                File flac = Fixtures.sine(dir, name + ".flac", rate, channels, 1.25,
                        "-c:a", "flac");
                assertEquals(name + " frames", rate * 3 / 2,
                        assertJoined(wav, flac, channels, rate));
                assertEquals(name + " frames", rate * 5 / 4,
                        assertJoined(flac, wav, channels, rate));
            }
        }
        // The encoder's delay and padding are no part of either song.
        for (String codec : new String[] {"libmp3lame:mp3", "aac:m4a"}) {
            String[] as = codec.split(":");
            File one = Fixtures.sine(dir, "one." + as[1], 44100, 2, 1, "-c:a", as[0]);
            File two = Fixtures.sine(dir, "two." + as[1], 44100, 2, 1.5, "-c:a", as[0]);
            assertEquals(as[1] + " frames", 44100, assertJoined(one, two, 2, 44100));
        }
        // Another rate and channel count in the queue, and DSD, which plays as PCM.
        assertJoined(new File(dir, "44100-1.wav"), new File(dir, "96000-2.flac"), 2, 48000);
        assertJoined(dsf("one.dsf", DSD64, 2, 1), dsf("two.dsf", DSD64 * 2, 2, 1), 2, RATE);
    }

    @Test
    public void aJoinOfTheSameFormatKeepsTheOutputStream() {
        File one = tone("one.wav", 2);
        File two = tone("two.wav", 2);
        start(FFaudioEngine.DEVICE_CHANNELS);
        play(one);
        int next = FFaudioEngine.queue(two.getPath());
        assertTrue("queued: " + next, next > 0);
        await("the first song", 5, () -> FFaudioEngine.status().position > 0.2);
        FFaudioEngine.Output before = FFaudioEngine.output();
        await("the next song", 8, () -> FFaudioEngine.status().handle == next
                && FFaudioEngine.status().position > 0.5);
        FFaudioEngine.Output after = FFaudioEngine.output();
        assertTrue(after.open);
        assertEquals("reopened", before.reopenCount, after.reopenCount);
        assertEquals("rate", before.sampleRate, after.sampleRate);
        assertEquals("device", before.deviceId, after.deviceId);
        assertTrue("the stream started over", after.callbacks > before.callbacks);
        assertEquals("a gap", before.shortfallFrames, after.shortfallFrames);
    }

    /**
     * {@code second}, queued shortly before {@code first} ends, gives the samples of both
     * songs rendered alone, end to end. Returns the frames of the first.
     */
    private int assertJoined(File first, File second, int channels, int rate) {
        float[] one = render(first, channels, rate);
        float[] two = render(second, channels, rate);
        float[] mix = new float[one.length + two.length + 8192 * channels];
        float[] buffer = new float[1024 * channels];
        int handle = play(first);
        int next = 0;
        int total = 0;
        long deadline = System.nanoTime() + 60_000_000_000L;
        do {
            assertTrue("offline render stalled", System.nanoTime() < deadline);
            if (next == 0 && total >= one.length - rate / 5 * channels) {
                next = FFaudioEngine.queue(second.getPath());
                assertTrue("queued: " + next, next > 0);
                sleep(300);
            }
            int got = FFaudioEngine.renderOffline(buffer, channels, rate);
            assertTrue("render: " + got, got >= 0);
            assertTrue("too long", total + got * channels <= mix.length);
            System.arraycopy(buffer, 0, mix, total, got * channels);
            total += got * channels;
            if (got == 0) sleep(5);
        } while (next == 0 || event(FFaudioEngine.EVENT_TRACK_ENDED, next) == null);
        String name = first.getName() + " + " + second.getName();
        assertTrue(name + " first never ended",
                event(FFaudioEngine.EVENT_TRACK_ENDED, handle) != null);
        assertEquals(name + " length", one.length + two.length, total);
        for (int i = 0; i < total; i++) {
            float expected = i < one.length ? one[i] : two[i - one.length];
            if (mix[i] != expected) {
                fail(name + " sample " + i + " of " + one.length + ": " + mix[i]
                        + " != " + expected);
            }
        }
        return one.length / channels;
    }

    /** A deep buffer wakes the phone's mixer far less often; its size bounds how late a pause or volume is heard. */
    @Test
    public void theOutputPlaysFromADeepBufferOfAtMostATenthOfASecond() throws IOException {
        start(FFaudioEngine.DEVICE_CHANNELS);
        int handle = play(tone("deep.wav", 10));
        awaitStarted(handle);
        sleep(2000);
        FFaudioEngine.Output output = FFaudioEngine.output();
        Log.i(TAG, "deep buffer " + output);
        assertEquals("power saving", 11, output.performanceMode); // AAUDIO_PERFORMANCE_MODE_POWER_SAVING
        assertTrue("buffer " + output.bufferSize, output.bufferSize <= output.sampleRate / 10);
        assertTrue("latency " + output.latencyMs, output.latencyMs > 0 && output.latencyMs < 300);
        assertEquals("underruns", 0, output.underruns);
        // The position is what has been heard: it keeps up with the clock, less the output's latency,
        // and lyrics that follow it neither stutter nor step back.
        double first = FFaudioEngine.status().position;
        double last = first, back = 0, early = 0, late = 0;
        long began = System.nanoTime();
        for (int i = 0; i < 200; i++) {
            sleep(25);
            double position = FFaudioEngine.status().position;
            double error = position - first - since(began);
            early = Math.max(early, error);
            late = Math.min(late, error);
            back = Math.max(back, last - position);
            last = position;
        }
        String drift = "position error " + late + " to " + early + ", stepped back " + back;
        Log.i(TAG, drift);
        // Callbacks come in clumps, so it moves in small steps: within one buffer of the clock.
        assertTrue(drift, early - late < 0.1 && back < 0.02);
        assertEquals(0, FFaudioEngine.pause(true));
        sleep(300);
        double paused = FFaudioEngine.status().position;
        sleep(500);
        assertEquals("paused within 0.3 s", paused, FFaudioEngine.status().position, 0.001);
    }

    // ---- source layouts ----

    /** Android gets the channels of the song, as the old players did: it downmixes or spatializes. */
    @Test
    public void aSurroundSongOpensASurroundStreamAndAStereoSongAStereoOne() throws IOException {
        File one = wave("one.wav", RATE, 2, 2, 1000, 0.25);
        File two = wave("surround.wav", RATE, 6, 2, 500, 0.25);
        File three = wave("three.wav", RATE, 2, 2, 700, 0.25);
        start(FFaudioEngine.DEVICE_CHANNELS);
        int first = play(one);
        int second = FFaudioEngine.queue(two.getPath());
        assertTrue("queued: " + second, second > 0);
        awaitStarted(first);
        assertEquals("stereo", 2, FFaudioEngine.output().channels);
        awaitEnded(first, 8);
        long ended = System.nanoTime();
        awaitStarted(second);
        Log.i(TAG, "silence while the stream changes: " + since(ended) + " s");
        await("a 5.1 stream", 3, () -> FFaudioEngine.output().open
                && FFaudioEngine.output().channels == 6);
        // CHANNEL_OUT_5POINT1 (front, centre, LFE, back), the mask the old players used.
        assertEquals("5.1 mask", 0x3F, FFaudioEngine.output().channelMask);
        Log.i(TAG, "5.1 song " + FFaudioEngine.output());
        int third = FFaudioEngine.queue(three.getPath());
        assertTrue("queued: " + third, third > 0);
        awaitStarted(third);
        await("a stereo stream", 3, () -> FFaudioEngine.output().open
                && FFaudioEngine.output().channels == 2);
        Log.i(TAG, "stereo song " + FFaudioEngine.output());
        for (int handle : new int[] {first, second, third}) {
            assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 8).reason);
        }
        assertEquals("underruns", 0, FFaudioEngine.output().shortfallFrames);
    }

    @Test
    public void aCrossfadeIntoAnotherLayoutSwitchesAsItStarts() throws IOException {
        File stereo = wave("stereo.wav", RATE, 2, 4, 1700, 0.25);
        File surround = surround("surround.wav", 4);
        start(FFaudioEngine.DEVICE_CHANNELS);
        int first = play(stereo);
        int second = FFaudioEngine.queueMix(surround.getPath(), 0, 1.5, false);
        assertTrue("queued: " + second, second > 0);
        awaitStarted(first);
        awaitStarted(second);
        assertTrue("still fading in", FFaudioEngine.status().position < 1);
        assertEquals("5.1 from the start of the mix", 6, FFaudioEngine.output().channels);
        assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(first, 8).reason);
        int third = FFaudioEngine.queueMix(stereo.getPath(), 0, 1.5, false);
        assertTrue("queued: " + third, third > 0);
        awaitStarted(third);
        assertTrue("still fading in", FFaudioEngine.status().position < 1);
        assertEquals("stereo from the start of the mix", 2, FFaudioEngine.output().channels);
        assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(second, 8).reason);
        assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(third, 8).reason);
        assertEquals("underruns", 0, FFaudioEngine.output().shortfallFrames);
    }

    @Test
    public void aLostDeviceInASurroundSongComesBackInSurround() throws IOException {
        File surround = surround("surround.wav", 4);
        start(FFaudioEngine.DEVICE_CHANNELS);
        int handle = play(surround);
        awaitStarted(handle);
        await("a 5.1 stream", 3, () -> FFaudioEngine.output().open
                && FFaudioEngine.output().channels == 6);
        await("playing", 3, () -> FFaudioEngine.status().position > 0.5);
        int reopens = FFaudioEngine.output().reopenCount;
        assertEquals(0, FFaudioEngine.debugDisconnect());
        await("reopened", 3, () -> FFaudioEngine.output().reopenCount > reopens
                && FFaudioEngine.output().open);
        double position = FFaudioEngine.status().position;
        await("playing on", 2, () -> FFaudioEngine.status().position > position + 0.3);
        assertEquals("5.1", 6, FFaudioEngine.output().channels);
        assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 8).reason);
    }

    @Test
    public void aRouteThatTakesStereoOnlyStillPlaysSurround() throws IOException {
        File surround = surround("surround.wav", 9);
        start(FFaudioEngine.DEVICE_CHANNELS);
        FFaudioEngine.debugRefuseAbove(2);
        long began = System.nanoTime();
        int handle = play(surround);
        awaitStarted(handle);
        assertEquals("stereo", 2, FFaudioEngine.output().channels);
        int reopens = FFaudioEngine.output().reopenCount;
        assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 15).reason);
        assertTrue("in time: " + since(began), since(began) < 11);
        FFaudioEngine.Output output = FFaudioEngine.output();
        assertEquals("underruns", 0, output.shortfallFrames);
        assertEquals("the stream stays", reopens, output.reopenCount);
        assertTrue("sound " + output.soundFrames, output.soundFrames > RATE * 17 / 2);
    }

    @Test
    public void aSurroundOpenThatFailsForAWhileIsTriedAgain() throws IOException {
        File surround = surround("surround.wav", 20);
        start(FFaudioEngine.DEVICE_CHANNELS);
        FFaudioEngine.debugRefuseAbove(2);
        int handle = play(surround);
        awaitStarted(handle);
        assertEquals("stereo while refused", 2, FFaudioEngine.output().channels);
        sleep(1500);
        FFaudioEngine.debugRefuseAbove(0);
        await("5.1 again", 10, () -> FFaudioEngine.output().open
                && FFaudioEngine.output().channels == 6);
        double position = FFaudioEngine.status().position;
        await("playing on", 2, () -> FFaudioEngine.status().position > position + 0.3);
        assertEquals("underruns", 0, FFaudioEngine.output().shortfallFrames);
    }

    @Test
    public void aSurroundSongAfterAFailedSwitchGetsSurroundAgain() throws IOException {
        File stereo = wave("stereo.wav", RATE, 2, 2, 1000, 0.25);
        File surround = surround("surround.wav", 20);
        start(FFaudioEngine.DEVICE_CHANNELS);
        int first = play(stereo);
        awaitStarted(first);
        FFaudioEngine.debugRefuseAbove(2);
        int second = FFaudioEngine.queue(surround.getPath());
        assertTrue("queued: " + second, second > 0);
        awaitStarted(second);
        await("playing downmixed", 3, () -> FFaudioEngine.status().position > 0.5);
        assertEquals("stereo while refused", 2, FFaudioEngine.output().channels);
        FFaudioEngine.debugRefuseAbove(0);
        await("5.1 again", 10, () -> FFaudioEngine.output().open
                && FFaudioEngine.output().channels == 6);
    }

    @Test
    public void aDeviceThatRefusesEverythingForAWhileComesBackInSurround() throws IOException {
        File surround = surround("surround.wav", 20);
        start(FFaudioEngine.DEVICE_CHANNELS);
        int handle = play(surround);
        awaitStarted(handle);
        await("a 5.1 stream", 3, () -> FFaudioEngine.output().open
                && FFaudioEngine.output().channels == 6);
        FFaudioEngine.debugRefuseOutput(true);
        assertEquals(0, FFaudioEngine.debugDisconnect());
        await("output closed", 3, () -> !FFaudioEngine.output().open);
        sleep(1500);
        FFaudioEngine.debugRefuseOutput(false);
        await("opened again", 5, () -> FFaudioEngine.output().open);
        assertEquals("5.1", 6, FFaudioEngine.output().channels);
        double position = FFaudioEngine.status().position;
        await("playing on", 3, () -> FFaudioEngine.status().position > position + 0.3);
    }

    @Test
    public void aSevenPointOneSongOnASixChannelRouteGetsSixChannels() throws IOException {
        File seven = wave("seven.wav", RATE, 8, 4, 500, 0.1);
        start(FFaudioEngine.DEVICE_CHANNELS);
        FFaudioEngine.debugRefuseAbove(6);
        int handle = play(seven);
        awaitStarted(handle);
        await("a 5.1 stream", 3, () -> FFaudioEngine.output().open
                && FFaudioEngine.output().channels == 6);
        assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(handle, 10).reason);
        assertEquals("underruns", 0, FFaudioEngine.output().shortfallFrames);
    }

    @Test
    public void aSurroundSongLoadedWhilePausedPlaysInSurround() throws IOException {
        File stereo = wave("stereo.wav", RATE, 2, 2, 1000, 0.25);
        File surround = surround("surround.wav", 2);
        start(FFaudioEngine.DEVICE_CHANNELS);
        int first = play(stereo);
        awaitStarted(first);
        assertEquals(0, FFaudioEngine.pause(true));
        sleep(2500); // past the time the paused output takes to rest
        int second = play(surround);
        assertEquals(0, FFaudioEngine.pause(true));
        sleep(500);
        assertEquals(0, FFaudioEngine.pause(false));
        awaitStarted(second);
        await("a 5.1 stream", 3, () -> FFaudioEngine.output().open
                && FFaudioEngine.output().channels == 6);
        assertEquals(FFaudioEngine.END_FINISHED, awaitEnded(second, 8).reason);
    }

    /** Offline, following the sources: a join of two layouts loses nothing and sounds as each alone. */
    @Test
    public void aJoinOfTwoLayoutsKeepsEverySampleOfBoth() throws IOException {
        File surround = surround("surround.wav", 0.5);
        File stereo = wave("stereo.wav", RATE, 2, 0.5, 700, 0.25);
        start(FFaudioEngine.OFFLINE);
        float[] alone = render(surround, 6, RATE);
        float[] after = render(stereo, 2, RATE);
        FFaudioEngine.debugFollowSource(8);
        int first = play(surround);
        int second = FFaudioEngine.queue(stereo.getPath());
        assertTrue("queued: " + second, second > 0);
        float[][] mixes = renderFollowing(second);
        assertArrayEquals("5.1", alone, mixes[6], 0f);
        assertArrayEquals("stereo", after, mixes[2], 0f);
        assertEquals(FFaudioEngine.END_FINISHED,
                event(FFaudioEngine.EVENT_TRACK_ENDED, first).reason);
    }

    @Test
    public void aStereoOnlyRouteGetsTheUsualDownmix() throws IOException {
        File surround = surround("surround.wav", 0.5);
        start(FFaudioEngine.OFFLINE);
        float[] usual = render(surround, 2, RATE);
        FFaudioEngine.debugFollowSource(2);
        float[] followed = renderFollowing(play(surround))[2];
        assertArrayEquals(usual, followed, 1e-4f);
    }

    @Test
    public void aStereoSongFadingIntoSurroundStaysInFront() throws IOException {
        File stereo = wave("stereo.wav", RATE, 2, 2, 1700, 0.25);
        File surround = surround("surround.wav", 2);
        start(FFaudioEngine.OFFLINE);
        FFaudioEngine.debugFollowSource(8);
        play(stereo);
        int second = FFaudioEngine.queueMix(surround.getPath(), 1, 1, false);
        assertTrue("queued: " + second, second > 0);
        float[][] mixes = renderFollowing(second);
        // The first second is stereo alone; the 5.1 blocks start with the mix.
        float[] mix = Arrays.copyOfRange(mixes[6], 0, RATE * 6);
        for (int channel = 0; channel < 6; channel++) {
            double heard = level(mix, 6, channel, 1700);
            assertTrue("stereo song in channel " + channel + ": " + heard,
                    channel < 2 ? heard > 0.01 : heard < 0.001);
        }
    }

    @Test
    public void theEqualizerAndTheTrackGainReachEveryChannel() throws IOException {
        File surround = surround("surround.wav", 2);
        start(FFaudioEngine.OFFLINE);
        FFaudioEngine.debugFollowSource(8);
        // -6 dB input gain, balance half to the right: only the front left is turned down further.
        assertEquals(0, FFaudioEngine.setEqualizer(eq(-6, 0.5, false, false, true)));
        int handle = play(surround);
        assertEquals(0, FFaudioEngine.setTrackGain(handle, 0.5f));
        float[] mix = renderFollowing(handle)[6];
        for (int channel = 0; channel < 6; channel++) {
            double expected = 0.1 * Math.pow(10, -6 / 20.0) * 0.5 * (channel == 0 ? 0.5 : 1);
            assertEquals("channel " + channel, expected,
                    level(mix, 6, channel, 500 * (channel + 1)), expected * 0.02);
        }
    }

    @Test
    public void aLiveMixEffectOnASurroundSongKeepsEveryChannel() throws IOException {
        File surround = surround("surround.wav", 4);
        for (String[] effect : new String[][] {{"0.260000", "highpass=f=260"},
                {"0.333333", "lowpass=f=1200"}, {"0.333333", "aecho=0.6:0.75:180|360:0.3|0.15"}}) {
            start(FFaudioEngine.OFFLINE);
            FFaudioEngine.debugFollowSource(8);
            int handle = play(surround);
            assertEquals(0, FFaudioEngine.setTrackFilters(handle,
                    FFaudioLifecycleTest.liveEffect(effect[0], effect[1])));
            float[] mix = renderFollowing(handle)[6];
            for (int channel = 0; channel < 6; channel++) {
                double heard = level(mix, 6, channel, 500 * (channel + 1));
                assertTrue(effect[1] + " channel " + channel + ": " + heard, heard > 0.008);
            }
            FFaudioEngine.shutdown();
        }
    }

    /** 5.1 with channel c at 500 (c + 1) Hz, amplitude 0.1. */
    private File surround(String name, double seconds) throws IOException {
        int frames = (int) (RATE * seconds);
        int[] samples = new int[frames * 6];
        for (int i = 0; i < frames; i++) {
            for (int c = 0; c < 6; c++) {
                samples[i * 6 + c] = (int) Math.round(
                        0.1 * 32767 * Math.sin(2 * Math.PI * 500 * (c + 1) * i / RATE));
            }
        }
        return Fixtures.wav(dir, name, RATE, 6, 16, samples);
    }

    /**
     * Offline with debugFollowSource(): renders until {@code last} ends, each block in the channels the current track
     * wants, and returns the audio by channel count. A block the tracks were held in (other channels) is dropped.
     */
    private float[][] renderFollowing(int last) {
        final int frames = 480;
        List<List<float[]>> blocks = new ArrayList<>();
        for (int i = 0; i <= 8; i++) blocks.add(new ArrayList<>());
        long deadline = System.nanoTime() + 60_000_000_000L;
        while (event(FFaudioEngine.EVENT_TRACK_ENDED, last) == null) {
            assertTrue("offline render stalled", System.nanoTime() < deadline);
            int wanted = FFaudioEngine.debugSourceChannels();
            int channels = wanted > 0 ? wanted : 2;
            float[] buffer = new float[frames * channels];
            int got = FFaudioEngine.renderOffline(buffer, channels, RATE);
            assertTrue("render: " + got, got >= 0);
            int next = FFaudioEngine.debugSourceChannels();
            if (next != 0 && next != channels) continue;
            if (got > 0) blocks.get(channels).add(Arrays.copyOf(buffer, got * channels));
            else sleep(5);
        }
        float[][] mixes = new float[9][];
        for (int channels = 0; channels <= 8; channels++) {
            int total = 0;
            for (float[] block : blocks.get(channels)) total += block.length;
            mixes[channels] = new float[total];
            int at = 0;
            for (float[] block : blocks.get(channels)) {
                System.arraycopy(block, 0, mixes[channels], at, block.length);
                at += block.length;
            }
        }
        return mixes;
    }

    // ---- equalizer, gain, channels, speed ----

    private static final int[][] GRAPHIC = {
        {63, 250, 1000, 4000, 16000},
        {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000},
        {25, 40, 63, 100, 160, 250, 400, 630, 1000, 1600, 2500, 4000, 6300, 10000, 16000},
        {20, 25, 31, 40, 50, 63, 80, 100, 125, 160, 200, 250, 315, 400, 500, 630, 800, 1000,
                1250, 1600, 2000, 2500, 3150, 4000, 5000, 6300, 8000, 10000, 12500, 16000, 20000},
    };

    /** The list of {@code me_set_equalizer()}, switched on; bands are type, Hz, dB, Q. */
    private static double[] eq(double inputGain, double balance, boolean compressor,
            boolean limiter, boolean parametric, double... bands) {
        double[] values = new double[11 + bands.length];
        double[] head = {1, inputGain, balance, compressor ? 1 : 0, 10, 150, -18, 3,
                limiter ? 1 : 0, parametric ? 1 : 0, bands.length / 4};
        System.arraycopy(head, 0, values, 0, head.length);
        System.arraycopy(bands, 0, values, head.length, bands.length);
        return values;
    }

    private static double[] graphic(int[] centers, double[] gains) {
        double[] bands = new double[centers.length * 4];
        for (int i = 0; i < centers.length; i++) {
            bands[4 * i + 1] = centers[i];
            bands[4 * i + 2] = gains[i];
            bands[4 * i + 3] = 1;
        }
        return bands;
    }

    private void set(double[] values) {
        assertEquals("equalizer", 0, FFaudioEngine.setEqualizer(values));
    }

    private File wave(String name, int rate, int channels, double seconds, int hertz,
            double amplitude) throws IOException {
        int frames = (int) (rate * seconds);
        int[] samples = new int[frames * channels];
        for (int i = 0; i < frames; i++) {
            int value = (int) Math.round(
                    amplitude * 32767 * Math.sin(2 * Math.PI * hertz * i / rate));
            for (int c = 0; c < channels; c++) samples[i * channels + c] = value;
        }
        return Fixtures.wav(dir, name, rate, channels, 16, samples);
    }

    /** The response in dB of what turned an impulse of 0.25 into {@code mix}. */
    private static double response(float[] mix, int rate, double hertz) {
        double real = 0, imaginary = 0;
        for (int i = 0; i < mix.length / 2; i++) {
            double angle = 2 * Math.PI * hertz * i / rate;
            real += mix[2 * i] * Math.cos(angle);
            imaginary += mix[2 * i] * Math.sin(angle);
        }
        return 20 * Math.log10(Math.hypot(real, imaginary) / 0.25);
    }

    private float[] impulse(int rate, double[] values) throws IOException {
        int[] samples = new int[rate * 3];
        samples[rate / 2 * 2] = samples[rate / 2 * 2 + 1] = 8192;
        File file = Fixtures.wav(dir, "impulse" + rate + ".wav", rate, 2, 16, samples);
        set(values);
        return render(file, 2, rate);
    }

    private static double peak(float[] mix, int from, int to) {
        double peak = 0;
        for (int i = from; i < to; i++) peak = Math.max(peak, Math.abs(mix[i]));
        return peak;
    }

    @Test
    public void theGraphicEqualizerMatchesTheAskedGainsAtEveryBandCenter() throws IOException {
        start(FFaudioEngine.OFFLINE);
        for (int rate : new int[] {44100, 48000}) {
            for (int[] centers : GRAPHIC) {
                double[] gains = new double[centers.length];
                for (int i = 0; i < gains.length; i++) gains[i] = i % 3 == 0 ? 8 : i % 3 == 1 ? -6 : 2;
                float[] mix = impulse(rate, eq(0, 0, false, false, false, graphic(centers, gains)));
                for (int i = 0; i < centers.length; i++) {
                    assertEquals(centers.length + " bands at " + centers[i] + " Hz, " + rate,
                            gains[i], response(mix, rate, centers[i]), 1);
                }
            }
        }
    }

    @Test
    public void eachParametricFilterAndTheirSumWithTheInputGainMatch() throws IOException {
        start(FFaudioEngine.OFFLINE);
        double[] peak = {0, 1000, 9, 1.4};
        double[] low = {1, 100, -6, 0.707};
        double[] high = {2, 8000, 6, 0.707};
        float[] one = impulse(RATE, eq(0, 0, false, false, true, peak));
        assertEquals("peak", 9, response(one, RATE, 1000), 1);
        assertEquals("far below the peak", 0, response(one, RATE, 50), 1);
        float[] two = impulse(RATE, eq(0, 0, false, false, true, low));
        assertEquals("low shelf corner", -3, response(two, RATE, 100), 1);
        assertEquals("low shelf", -6, response(two, RATE, 20), 1);
        assertEquals("above the low shelf", 0, response(two, RATE, 2000), 1);
        float[] three = impulse(RATE, eq(0, 0, false, false, true, high));
        assertEquals("high shelf corner", 3, response(three, RATE, 8000), 1);
        assertEquals("high shelf", 6, response(three, RATE, 20000), 1);
        assertEquals("below the high shelf", 0, response(three, RATE, 500), 1);
        double[] all = new double[12];
        System.arraycopy(peak, 0, all, 0, 4);
        System.arraycopy(low, 0, all, 4, 4);
        System.arraycopy(high, 0, all, 8, 4);
        float[] sum = impulse(RATE, eq(-3, 0, false, false, true, all));
        for (int hertz : new int[] {20, 100, 1000, 8000, 20000}) {
            assertEquals("sum at " + hertz, response(one, RATE, hertz)
                    + response(two, RATE, hertz) + response(three, RATE, hertz) - 3,
                    response(sum, RATE, hertz), 1);
        }
    }

    @Test
    public void anEqualizerThatAsksForNothingChangesNoSampleAndBadValuesAreRefused()
            throws IOException {
        start(FFaudioEngine.OFFLINE);
        File file = wave("plain.wav", RATE, 2, 1, 997, 0.5);
        float[] plain = render(file, 2, RATE);
        double[] zeros = new double[GRAPHIC[1].length];
        double[][] neutral = {
            {0, 0, 0, 0, 10, 150, -18, 3, 1, 1, 0},
            eq(0, 0, false, true, false, graphic(GRAPHIC[1], zeros)),
            eq(0, 0, false, true, true),
            eq(0, 0, false, true, true, 0, 1000, 0, 1),
        };
        for (double[] values : neutral) {
            set(values);
            assertArrayEquals(plain, render(file, 2, RATE), 1e-6f);
        }
        double[] five = new double[5];
        double[] good = eq(0, 0, false, true, false, graphic(GRAPHIC[0], five));
        double[][] bad = {
            {1},
            eq(0, 0, false, true, false, graphic(new int[] {1, 2, 3, 4, 5, 6, 7}, new double[7])),
            eq(0, 0, false, true, false, graphic(new int[] {63, 250, 250, 4000, 16000}, five)),
            eq(0, 0, false, true, false, graphic(new int[] {0, 250, 1000, 4000, 16000}, five)),
            eq(0, 0, false, true, false, graphic(GRAPHIC[0], new double[] {0, 0, 25, 0, 0})),
            eq(0, 0, false, true, true, new double[21 * 4]),
            eq(0, 0, false, true, true, 0, 9, 1, 1),
            eq(0, 0, false, true, true, 3, 100, 1, 1),
            eq(0, 0, false, true, true, 0, 100, 1, 41),
            eq(Double.NaN, 0, false, true, false, graphic(GRAPHIC[0], five)),
            java.util.Arrays.copyOf(good, good.length - 1),
        };
        set(eq(-6, 0, false, true, true));
        for (double[] values : bad) {
            assertTrue("refused", FFaudioEngine.setEqualizer(values) < 0);
        }
        // What was in force stays.
        assertEquals(0.5 * Math.pow(10, -6 / 20.0),
                level(render(file, 2, RATE), 2, 0, 997), 0.005);
    }

    @Test
    public void balanceCompressorLimiterAndBoostKeepTheirLevels() throws IOException {
        start(FFaudioEngine.OFFLINE);
        File half = wave("half.wav", RATE, 2, 2, 1000, 0.5);
        set(eq(0, 0.5, false, true, true));
        float[] mix = render(half, 2, RATE);
        assertEquals("balance lowers the left", 0.25, level(mix, 2, 0, 1000), 0.005);
        assertEquals("right", 0.5, level(mix, 2, 1, 1000), 0.005);
        set(eq(0, -0.75, false, true, true));
        mix = render(half, 2, RATE);
        assertEquals("left", 0.5, level(mix, 2, 0, 1000), 0.005);
        assertEquals("balance lowers the right", 0.125, level(mix, 2, 1, 1000), 0.005);

        // -6 dBFS against -18 dB at 3:1: 4 dB stay above the threshold.
        set(eq(0, 0, true, false, true));
        double compressed = level(render(half, 2, RATE), 2, 0, 1000);
        assertEquals("compressor", -14, 20 * Math.log10(compressed), 1);

        double ceiling = Math.pow(10, -0.5 / 20) + 0.001;
        File full = wave("full.wav", RATE, 2, 2, 1000, 1);
        set(eq(12, 0, false, true, true));
        mix = render(full, 2, RATE);
        assertTrue("limiter: " + peak(mix, 0, mix.length), peak(mix, 0, mix.length) <= ceiling);
        assertTrue("limited, not muted", level(mix, 2, 0, 1000) > 0.85);

        // The boost of a song: no equalizer, never above full scale, at most +12 dB with it.
        set(new double[] {0, 0, 0, 0, 10, 150, -18, 3, 1, 1, 0});
        File quiet = wave("quiet.wav", RATE, 2, 2, 1000, 0.05);
        assertEquals("boost of 6 dB", 0.1, level(boosted(quiet, 2), 2, 0, 1000), 0.001);
        mix = boosted(full, 4);
        assertTrue("boost: " + peak(mix, 0, mix.length), peak(mix, 0, mix.length) <= ceiling);
        assertTrue("limited, not muted", level(mix, 2, 0, 1000) > 0.85);
        set(eq(12, 0, false, true, true));
        assertEquals("input gain and boost stop at 12 dB", 0.05 * Math.pow(10, 0.6),
                level(boosted(quiet, 4), 2, 0, 1000), 0.003);
        // The player volume applies after the limiter.
        assertEquals(0, FFaudioEngine.setVolume(0.5f));
        mix = boosted(full, 4);
        // The volume ramps from its old value over the first frames.
        assertTrue("volume after the limiter", peak(mix, RATE / 5, mix.length) <= ceiling / 2);
        assertTrue("half, not muted", level(mix, 2, 0, 1000) > 0.4);
        assertEquals(0, FFaudioEngine.setVolume(1f));
    }

    private float[] boosted(File file, float gain) {
        int handle = play(file);
        assertEquals(0, FFaudioEngine.setTrackGain(handle, gain));
        return renderRest(handle);
    }

    private float[] renderRest(int handle) {
        return renderRest(handle, RATE);
    }

    private float[] renderRest(int handle, int rate) {
        float[] buffer = new float[997 * 2];
        List<float[]> blocks = new ArrayList<>();
        int total = 0;
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (event(FFaudioEngine.EVENT_TRACK_ENDED, handle) == null) {
            assertTrue("offline render stalled", System.nanoTime() < deadline);
            int got = FFaudioEngine.renderOffline(buffer, 2, rate);
            assertTrue("render: " + got, got >= 0);
            blocks.add(java.util.Arrays.copyOf(buffer, got * 2));
            total += got * 2;
            if (got == 0) sleep(5);
        }
        float[] mix = new float[total];
        int at = 0;
        for (float[] block : blocks) {
            System.arraycopy(block, 0, mix, at, block.length);
            at += block.length;
        }
        return mix;
    }

    /** At least {@code frames} frames of the offline mix, two channels. */
    private float[] renderSome(int frames) {
        float[] mix = new float[(frames + 1024) * 2];
        float[] buffer = new float[1024 * 2];
        int total = 0;
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (total < frames) {
            assertTrue("offline render stalled", System.nanoTime() < deadline);
            int got = FFaudioEngine.renderOffline(buffer, 2, RATE);
            assertTrue("render: " + got, got >= 0);
            System.arraycopy(buffer, 0, mix, total * 2, got * 2);
            total += got;
            if (got == 0) sleep(5);
        }
        return java.util.Arrays.copyOf(mix, total * 2);
    }

    /** Float PCM of a 1 kHz tone at 0.25; {@code broken} spoils a frame at each of its times. */
    private File floats(String name, double seconds, int bits, boolean broken) throws IOException {
        int frames = (int) (RATE * seconds), bytes = bits / 8;
        double[] samples = new double[frames * 2];
        for (int i = 0; i < frames; i++) {
            samples[2 * i] = samples[2 * i + 1] = 0.25 * Math.sin(2 * Math.PI * 1000 * i / RATE);
        }
        double[][] bad = {
            {0.5, Double.NaN}, {0.6, Double.POSITIVE_INFINITY}, {0.7, Double.NEGATIVE_INFINITY},
            {0.8, bits == 64 ? 1e300 : 3e38}, {1.5, Double.NaN}, {1.6, Double.POSITIVE_INFINITY},
            {2.5, Double.NEGATIVE_INFINITY}, {2.6, Double.NaN},
        };
        for (double[] each : broken ? bad : new double[0][]) {
            int frame = (int) (each[0] * RATE);
            samples[2 * frame] = samples[2 * frame + 1] = each[1];
        }
        ByteBuffer wav = ByteBuffer.allocate(44 + samples.length * bytes)
                .order(ByteOrder.LITTLE_ENDIAN);
        wav.put("RIFF".getBytes()).putInt(36 + samples.length * bytes).put("WAVEfmt ".getBytes());
        wav.putInt(16).putShort((short) 3).putShort((short) 2).putInt(RATE);
        wav.putInt(RATE * 2 * bytes).putShort((short) (2 * bytes)).putShort((short) bits);
        wav.put("data".getBytes()).putInt(samples.length * bytes);
        for (double sample : samples) {
            if (bits == 64) wav.putDouble(sample);
            else wav.putFloat((float) sample);
        }
        File file = new File(dir, name);
        Files.write(file.toPath(), wav.array());
        return file;
    }

    @Test
    public void brokenSamplesPlayAsSilenceAndSpoilNothingAfterThem() throws IOException {
        double[] off = {0, 0, 0, 0, 10, 150, -18, 3, 1, 1, 0};
        double[] gains = {6, 6, 6, 6, 6, 6, 6, 6, 6, 6};
        double[] loud = eq(6, 0, true, true, false, graphic(GRAPHIC[1], gains));
        double[] narrow = eq(0, 0, false, false, true, 0, 1000, 6, 1, 1, 80, 4, 0.7);
        StringBuilder wrong = new StringBuilder();
        Object[][] cases = {
            // name, equalizer, boost, speed, pitch, filters of the first song, cross fade, bits
            {"equalizer off", off, 1f, 1.0, 1.0, "", 0.0, 32},
            {"boost", off, 3f, 1.0, 1.0, "", 0.0, 32},
            {"filters", narrow, 1f, 1.0, 1.0, "", 0.0, 32},
            {"all stages", loud, 2f, 1.0, 1.0, "", 0.0, 32},
            {"all stages, 64 bits", loud, 2f, 1.0, 1.0, "", 0.0, 64},
            {"tempo", loud, 1f, 1.25, 1.0, "", 0.0, 32},
            {"pitch", loud, 1f, 1.0, 1.2, "", 0.0, 32},
            {"cross fade", loud, 1f, 1.0, 1.0, "", 1.0, 32},
            {"live muffled", off, 1f, 1.0, 1.0,
                    FFaudioLifecycleTest.liveEffect("0.333333", "lowpass=f=1200"), 0.0, 32},
            {"live bass handoff", off, 1f, 1.0, 1.0,
                    FFaudioLifecycleTest.liveEffect("0.260000", "highpass=f=260"), 0.0, 32},
            {"live echo", off, 1f, 1.0, 1.0, FFaudioLifecycleTest.liveEffect(
                    "0.333333", "aecho=0.6:0.75:180|360:0.3|0.15"), 0.0, 32},
        };
        for (int rate : new int[] {RATE, 44100}) {
            for (Object[] each : cases) {
                int bits = (Integer) each[7];
                float[][] mixes = new float[2][];
                for (int broken = 0; broken < 2; broken++) {
                    File one = floats("one" + broken + ".wav", 3, bits, broken == 1);
                    File two = floats("two.wav", 2, bits, false);
                    start(FFaudioEngine.OFFLINE);
                    set((double[]) each[1]);
                    assertEquals(0, FFaudioEngine.setSpeed((Double) each[3], true));
                    assertEquals(0, FFaudioEngine.setPitch((Double) each[4]));
                    assertEquals(0, FFaudioEngine.setCrossfade((Double) each[6]));
                    int first = play(one), next = FFaudioEngine.queue(two.getPath());
                    assertTrue("queued: " + next, next > 0);
                    if (!each[5].equals("")) {
                        assertEquals(0, FFaudioEngine.setTrackFilters(first, (String) each[5]));
                    }
                    assertEquals(0, FFaudioEngine.setTrackGain(first, (Float) each[2]));
                    assertEquals(0, FFaudioEngine.setTrackGain(next, (Float) each[2]));
                    sleep(300);
                    mixes[broken] = renderRest(next, rate);
                    assertEquals(0, FFaudioEngine.setCrossfade(0));
                    assertEquals(0, FFaudioEngine.shutdown());
                }
                String name = "\n" + each[0] + " at " + rate + ": ";
                float[] clean = mixes[0], mix = mixes[1];
                if (Math.abs(clean.length - mix.length) > rate / 50) {
                    wrong.append(name).append("length ").append(mix.length / 2)
                            .append(" for ").append(clean.length / 2);
                }
                int bad = 0;
                for (float sample : mix) if (!(Math.abs(sample) < 4)) bad++;
                if (bad > 0) wrong.append(name).append(bad).append(" broken samples came out");
                double speed = (Double) each[3];
                int end = Math.min(clean.length, mix.length) / 2;
                int[][] parts = {
                    {(int) (1.9 * rate / speed), (int) (2.3 * rate / speed)},
                    {end - (int) (1.5 * rate / speed), end - (int) (0.2 * rate / speed)},
                };
                for (int part = 0; part < 2; part++) {
                    double want = rms(clean, parts[part]), got = rms(mix, parts[part]);
                    if (!(Math.abs(got - want) < 0.03 * want)) {
                        wrong.append(name).append(part == 0 ? "rest of the song " : "next song ")
                                .append(got).append(" for ").append(want);
                    }
                }
            }
        }
        assertEquals("", wrong.toString());
    }

    private static double rms(float[] mix, int[] frames) {
        double sum = 0;
        for (int i = frames[0] * 2; i < frames[1] * 2; i++) sum += mix[i] * mix[i];
        return Math.sqrt(sum / ((frames[1] - frames[0]) * 2));
    }

    @Test
    public void aChangeDuringPlaybackDoesNotClickAndNoSampleIsLostAtTheEndOrASeek()
            throws IOException {
        start(FFaudioEngine.OFFLINE);
        File file = wave("change.wav", RATE, 2, 3, 1000, 0.25);
        int handle = play(file);
        float[] before = renderSome(RATE);
        set(eq(0, 0, false, true, true, 0, 1000, 6, 1));
        float[] after = renderRest(handle);
        float[] mix = java.util.Arrays.copyOf(before, before.length + after.length);
        System.arraycopy(after, 0, mix, before.length, after.length);
        assertEquals("frames with a filter", RATE * 3, mix.length / 2);
        double step = 0;
        for (int i = 2; i < mix.length; i += 2) step = Math.max(step, Math.abs(mix[i] - mix[i - 2]));
        assertTrue("click: " + step, step < 0.5 * 2 * Math.PI * 1000 / RATE * 1.15);
        // The delay of a change: the 30 ms cross fade from the next block on.
        double boosted = 0.25 * Math.pow(10, 6 / 20.0);
        assertTrue("delay", peak(mix, before.length + RATE / 10 * 2, before.length + RATE / 5 * 2)
                > boosted * 0.97);

        handle = play(file);
        renderSome(RATE / 2);
        assertEquals(0, FFaudioEngine.seek(2));
        sleep(500);
        float[] rest = renderRest(handle);
        assertEquals("after the seek", RATE, rest.length / 2);
        assertEquals("filtered after the seek", boosted, level(rest, 2, 0, 1000), 0.01);
    }

    @Test
    public void aQueuedSongTakesItsOwnBoostOnItsFirstSample() throws IOException {
        start(FFaudioEngine.OFFLINE);
        File one = wave("one-boost.wav", RATE, 2, 1, 1000, 0.1);
        File two = wave("two-boost.wav", RATE, 2, 1, 1000, 0.1);
        int first = play(one);
        int next = FFaudioEngine.queue(two.getPath());
        assertTrue("queued: " + next, next > 0);
        assertEquals(0, FFaudioEngine.setTrackGain(first, 1));
        assertEquals(0, FFaudioEngine.setTrackGain(next, 2));
        sleep(500);
        float[] mix = renderRest(next);
        assertEquals(RATE * 2, mix.length / 2);
        assertEquals("first", 0.1, peak(mix, 0, RATE * 2), 0.001);
        // 0.001 of 0.2 is 0.04 dB
        assertEquals("next, from its start", 0.2, peak(mix, RATE * 2, RATE * 2 + 960), 0.001);
    }

    @Test
    public void monoIsAsLoudOnBothSpeakersAndSurroundKeepsItsOrder() throws IOException {
        start(FFaudioEngine.OFFLINE);
        float[] mix = render(wave("mono.wav", RATE, 1, 1, 1000, 0.5), 2, RATE);
        assertEquals("left", 0.5, level(mix, 2, 0, 1000), 0.003);
        assertEquals("right", 0.5, level(mix, 2, 1, 1000), 0.003);
        int[] samples = new int[RATE * 6];
        for (int i = 0; i < RATE; i++) {
            for (int c = 0; c < 6; c++) {
                samples[i * 6 + c] = (int) Math.round(
                        8192 * Math.sin(2 * Math.PI * 500 * (c + 1) * i / RATE));
            }
        }
        File surround = Fixtures.wav(dir, "surround.wav", RATE, 6, 16, samples);
        mix = render(surround, 6, RATE);
        for (int c = 0; c < 6; c++) {
            for (int tone = 0; tone < 6; tone++) {
                assertEquals("channel " + c + " tone " + tone, c == tone ? 0.25 : 0,
                        level(mix, 6, c, 500 * (tone + 1)), 0.005);
            }
        }
    }

    @Test
    public void theSpatialSettingReachesTheStream() {
        File file = tone("spatial.wav", 6);
        start(FFaudioEngine.DEVICE_CHANNELS);
        int handle = play(file);
        awaitStarted(handle);
        boolean reported = android.os.Build.VERSION.SDK_INT >= 32;
        if (reported) assertEquals("auto", 1, FFaudioEngine.output().spatial);
        assertEquals(0, FFaudioEngine.setSpatial(false));
        await("a stream that may not be spatialized", 5, () -> FFaudioEngine.output().open
                && (!reported || FFaudioEngine.output().spatial == 2));
        double at = FFaudioEngine.status().position;
        await("playback goes on", 5, () -> FFaudioEngine.status().position > at + 0.3);
        assertEquals(0, FFaudioEngine.setSpatial(true));
        await("spatialized again", 5, () -> FFaudioEngine.output().open
                && (!reported || FFaudioEngine.output().spatial == 1));
    }

    @Test
    public void speedAndPitchKeepLengthPositionAndCompletion() throws IOException {
        start(FFaudioEngine.OFFLINE);
        File file = wave("speed.wav", RATE, 2, 4, 1000, 0.5);
        double up = Math.pow(2, 4 / 12.0);
        double[][] cases = {
            // speed, pitch, keepPitch
            {0.25, 1, 1}, {4, 1, 1}, {1.5, 1, 0}, {0.5, 1, 0}, {1, up, 1}, {1.5, up, 1},
            {0.25, 2, 1}, {4, 0.5, 1}, {1.5, up, 0},
        };
        for (double[] each : cases) {
            double speed = each[0], pitch = each[1];
            boolean keep = each[2] == 1;
            String name = speed + "x pitch " + pitch + " keep " + keep;
            assertEquals(0, FFaudioEngine.setSpeed(speed, keep));
            assertEquals(0, FFaudioEngine.setPitch(pitch));
            int handle = play(file);
            float[] half = renderSome((int) (RATE * 2 / speed));
            FFaudioEngine.Status status = FFaudioEngine.status();
            assertEquals(name + " duration", 4, status.duration, 0.05);
            assertEquals(name + " position",
                    half.length / 2.0 / RATE * speed, status.position, 0.1 + 0.1 * speed);
            float[] rest = renderRest(handle);
            assertEquals(name + " length", 4 / speed, (half.length + rest.length) / 2.0 / RATE,
                    0.15);
            assertEquals(name + " end", FFaudioEngine.END_FINISHED,
                    event(FFaudioEngine.EVENT_TRACK_ENDED, handle).reason);
            int rises = 0;
            for (int i = half.length / 2; i < half.length - 2; i += 2) {
                if (half[i] < 0 && half[i + 2] >= 0) rises++;
            }
            double heard = 1000 * pitch * (keep ? 1 : speed);
            assertEquals(name + " tone", heard, rises / (half.length / 4.0 / RATE), heard * 0.04);
        }
    }

    @Test
    public void skipSilenceDropsAPauseAndKeepsThePositionInTheSong() throws IOException {
        start(FFaudioEngine.OFFLINE);
        int[] samples = new int[RATE * 4 * 2];
        for (int i = 0; i < RATE * 4; i++) {
            if (i >= RATE && i < RATE * 3) continue;
            samples[2 * i] = samples[2 * i + 1] =
                    (int) Math.round(8192 * Math.sin(2 * Math.PI * 1000 * i / RATE));
        }
        File file = Fixtures.wav(dir, "pause.wav", RATE, 2, 16, samples);
        assertEquals(0, FFaudioEngine.setSkipSilence(true));
        int handle = play(file);
        float[] head = renderSome(RATE * 3 / 2);
        assertEquals("position after the pause", head.length / 2.0 / RATE + 1.9,
                FFaudioEngine.status().position, 0.15);
        assertEquals("duration", 4, FFaudioEngine.status().duration, 0.05);
        float[] rest = renderRest(handle);
        assertEquals("100 ms of the pause stay", 2.1, (head.length + rest.length) / 2.0 / RATE,
                0.05);
        assertEquals(0, FFaudioEngine.setSkipSilence(false));
        assertEquals("off", RATE * 4, render(file, 2, RATE).length / 2);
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
        /** Only what is not a playlist does not say how long it is. */
        volatile boolean segmentsWithoutLength;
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
        /** A part that is asked for comes without its length, as the app's relay sends one. */
        volatile boolean partsWithoutLength;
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
                if (partsWithoutLength && from > 0 && from < body.length) {
                    out.write(("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes " + from
                            + "/*\r\nConnection: close\r\n\r\n").getBytes());
                    out.write(body, (int) from, body.length - (int) from);
                    client.close();
                    return;
                }
                boolean segment = !file.getName().endsWith(".m3u8");
                if (segmentsWithoutLength ? segment : chunked || noLength) {
                    out.write(("HTTP/1.1 200 OK\r\n" + (station ? "icy-name: Test\r\n" : "")
                            + (chunked ? "Transfer-Encoding: chunked\r\n" : "")
                            + "Connection: close\r\n\r\n").getBytes());
                    if (chunked) out.write((Integer.toHexString(body.length) + "\r\n").getBytes());
                    if (file.getName().equals(cut)) {
                        cut = null;
                        out.write(body, 0, body.length / 2);
                        client.close();
                        return;
                    }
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
