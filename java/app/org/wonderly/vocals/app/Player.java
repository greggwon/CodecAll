package org.wonderly.vocals.app;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;

/**
 * Plays received voice as it arrives (CodecAll's AudioOutput.swift): the
 * output filters and gain from Settings, and a lead of silence whenever
 * playback restarts after running dry, since network voice arrives with
 * jitter. Running dry mid-transmission (new audio within half a second)
 * grows the lead by 0.2 s, up to 1 s.
 */
final class Player {
    private final LinkedBlockingQueue<short[]> queue = new LinkedBlockingQueue<>();
    private volatile boolean running;
    private Thread thread;
    private double prebuffer = 0.3;
    private static final double MAX_PREBUFFER = 1.0;
    private final Biquad hpf = Biquad.highPass(180, 1 / Math.sqrt(2), 8000);
    private final Biquad cut = Biquad.peaking(250, -4, 1.4, 8000);
    private final Biquad[] lpf = { Biquad.lowPass(3000, 0.5412, 8000), Biquad.lowPass(3000, 1.3066, 8000) };

    void start() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(this::run, "player");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
        }
        queue.clear();
    }

    void play(short[] pcm) {
        if (running) {
            queue.add(pcm);
        }
    }

    private void run() {
        SourceDataLine line;
        try {
            line = AudioSystem.getSourceDataLine(MicInput.PCM8K);
            line.open(MicInput.PCM8K, 8000 * 2 * 2);
            line.start();
        } catch (LineUnavailableException e) {
            System.err.println("no audio output: " + e.getMessage());
            running = false;
            return;
        }
        boolean dry = true;
        long dryAt = 0;
        try {
            while (running) {
                short[] pcm = queue.poll(50, TimeUnit.MILLISECONDS);
                if (pcm == null) {
                    if (!dry && line.available() >= line.getBufferSize()) {
                        dry = true;
                        dryAt = System.nanoTime();
                    }
                    continue;
                }
                if (dry) {
                    if (dryAt != 0 && System.nanoTime() - dryAt < 500_000_000L && prebuffer < MAX_PREBUFFER) {
                        prebuffer = Math.min(MAX_PREBUFFER, prebuffer + 0.2);
                    }
                    byte[] silence = new byte[(int) (prebuffer * 8000) * 2];
                    line.write(silence, 0, silence.length);
                    dry = false;
                }
                byte[] raw = shape(pcm);
                line.write(raw, 0, raw.length);
            }
        } catch (InterruptedException e) {
            // stop()
        } finally {
            line.stop();
            line.flush();
            line.close();
        }
    }

    private byte[] shape(short[] pcm) {
        boolean highPass = Settings.flag(Settings.OUT_HIGH_PASS, true);
        boolean lowMidCut = Settings.flag(Settings.OUT_LOW_MID_CUT, false);
        boolean lowPass = Settings.flag(Settings.OUT_LOW_PASS, false);
        double gain = Settings.flag(Settings.MUTE, false) ? 0 : Math.pow(10, Settings.number(Settings.OUT_GAIN, 12) / 20);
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
        return raw;
    }
}
