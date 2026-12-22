package com.antonkarpenko.ffmpegkit.ffaudio;

import static org.junit.Assert.assertTrue;

import com.antonkarpenko.ffmpegkit.FFmpegKit;
import com.antonkarpenko.ffmpegkit.FFmpegSession;
import com.antonkarpenko.ffmpegkit.ReturnCode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Test audio, made at run time by FFmpegKit. */
final class Fixtures {
    private Fixtures() {}

    static String ffmpeg(String... args) {
        FFmpegSession session = FFmpegKit.executeWithArguments(args);
        assertTrue("FFmpegKit failed: " + Arrays.toString(args),
                ReturnCode.isSuccess(session.getReturnCode()));
        return session.getOutput();
    }

    static File sine(File dir, String name, int rate, int channels, double seconds,
            String... codec) {
        File out = new File(dir, name);
        List<String> args = new ArrayList<>(Arrays.asList(
                "-y", "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=" + rate,
                "-t", Double.toString(seconds), "-ac", Integer.toString(channels)));
        args.addAll(Arrays.asList(codec));
        args.add(out.getPath());
        ffmpeg(args.toArray(new String[0]));
        return out;
    }

    /** Integer PCM WAV holding exactly the given interleaved samples. */
    static File wav(File dir, String name, int rate, int channels, int bits, int[] samples)
            throws IOException {
        int bytes = bits / 8;
        int data = samples.length * bytes;
        ByteBuffer buffer = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put("RIFF".getBytes()).putInt(36 + data).put("WAVEfmt ".getBytes());
        buffer.putInt(16).putShort((short) 1).putShort((short) channels).putInt(rate);
        buffer.putInt(rate * channels * bytes).putShort((short) (channels * bytes));
        buffer.putShort((short) bits).put("data".getBytes()).putInt(data);
        for (int sample : samples) {
            for (int b = 0; b < bytes; b++) buffer.put((byte) (sample >> (8 * b)));
        }
        File out = new File(dir, name);
        try (FileOutputStream stream = new FileOutputStream(out)) {
            stream.write(buffer.array());
        }
        return out;
    }
}
