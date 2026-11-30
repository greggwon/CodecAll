package org.wonderly.vocals.app;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

/** 8 kHz mono 16-bit WAV files. */
final class Wav {
    private Wav() {}

    static void write(File f, short[] pcm) throws IOException {
        byte[] raw = new byte[pcm.length * 2];
        for (int i = 0; i < pcm.length; i++) {
            raw[2 * i] = (byte) pcm[i];
            raw[2 * i + 1] = (byte) (pcm[i] >> 8);
        }
        AudioSystem.write(new AudioInputStream(new ByteArrayInputStream(raw), MicInput.PCM8K, pcm.length),
                AudioFileFormat.Type.WAVE, f);
    }
}
