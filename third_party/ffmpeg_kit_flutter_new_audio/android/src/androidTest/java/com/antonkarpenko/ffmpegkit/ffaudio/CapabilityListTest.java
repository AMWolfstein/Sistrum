package com.antonkarpenko.ffmpegkit.ffaudio;

import static org.junit.Assert.assertFalse;

import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Writes the capability lists of the shared FFmpeg to the log, as a reference. Named to run before
 * the engine tests: until FFaudio leaves the log callback alone, FFmpegKit loses its output after
 * the engine ran in the process.
 */
@RunWith(AndroidJUnit4.class)
public class CapabilityListTest {
    @Test
    public void listsCapabilitiesOfTheSharedFfmpeg() {
        for (String list : new String[] {
                "-buildconf", "-decoders", "-encoders", "-demuxers", "-filters", "-protocols"}) {
            String output = Fixtures.ffmpeg("-hide_banner", list);
            assertFalse(list + " gave no output", output.trim().isEmpty());
            for (String line : output.split("\n")) Log.i("MornyeCapability", list + " " + line);
        }
    }
}
