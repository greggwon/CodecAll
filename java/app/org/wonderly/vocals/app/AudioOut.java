package org.wonderly.vocals.app;

import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;

/**
 * Plays 8 kHz mono PCM through the default output (CodecAll's
 * AudioOutput.swift): 180 Hz high-pass (optional) -> 250 Hz cut (-4 dB,
 * optional) -> 3 kHz low-pass (4th order, optional) -> gain -> clamp.
 * Each play runs on its own thread and calls done on it when finished.
 */
public final class AudioOut {
    private AudioOut() {}

    public static void play(short[] pcm, Runnable done) {
        boolean highPass = Settings.flag(Settings.OUT_HIGH_PASS, true);
        boolean lowMidCut = Settings.flag(Settings.OUT_LOW_MID_CUT, false);
        boolean lowPass = Settings.flag(Settings.OUT_LOW_PASS, false);
        double gain = Settings.flag(Settings.MUTE, false) ? 0 : Math.pow(10, Settings.number(Settings.OUT_GAIN, 12) / 20);
        new Thread(() -> {
            Biquad hpf = Biquad.highPass(180, 1 / Math.sqrt(2), 8000);
            Biquad cut = Biquad.peaking(250, -4, 1.4, 8000);
            Biquad[] lpf = { Biquad.lowPass(3000, 0.5412, 8000), Biquad.lowPass(3000, 1.3066, 8000) };
            byte[] raw = new byte[pcm.length * 2];
            for (int i = 0; i < pcm.length; i++) {
                float x = pcm[i];
                if (highPass) x = hpf.process(x);
                if (lowMidCut) x = cut.process(x);
                if (lowPass) x = lpf[1].process(lpf[0].process(x));
                int y = (int) Math.max(-32768, Math.min(32767, Math.round(x * gain)));
                raw[2 * i] = (byte) y;
                raw[2 * i + 1] = (byte) (y >> 8);
            }
            try {
                SourceDataLine line = AudioSystem.getSourceDataLine(MicInput.PCM8K);
                line.open(MicInput.PCM8K);
                line.start();
                line.write(raw, 0, raw.length);
                line.drain();
                line.close();
            } catch (LineUnavailableException e) {
                System.err.println("no audio output: " + e.getMessage());
            } finally {
                if (done != null) {
                    done.run();
                }
            }
        }, "play").start();
    }
}
