package org.wonderly.vocals.app;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.function.Consumer;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.TargetDataLine;

/**
 * Microphone capture as 8 kHz mono PCM in vocoder-sized frames (CodecAll's
 * AudioInput.swift): 200 Hz high-pass (4th order), then the voice EQ or
 * the fixed 350 Hz cut, then the optional compressor. Frames go to onFrame
 * on the capture thread. Java Sound cannot set the device's input level,
 * so there is no AGC here: the level is measured and shown only.
 */
public final class MicInput {
    static final AudioFormat PCM8K = new AudioFormat(8000, 16, 1, true, false);

    public volatile Consumer<short[]> onFrame = f -> {};
    /** Called once the capture thread has finished, after stop(). */
    public volatile Runnable onStopped = () -> {};
    public boolean highPass = true, lowMidCut = true, voiceEQ = true, compress;
    /** When set, everything sent to the encoder is written here as a WAV on stop. */
    public File recordFile;
    public final SpectrumAnalyzer spectrum = new SpectrumAnalyzer();
    public final MicEQ eq = new MicEQ();
    public final MicCompressor comp = new MicCompressor();
    /** Speech level (smoothed frame RMS over voiced frames), and the room's noise floor, dBFS. */
    public volatile double levelDBFS = -90, noiseDBFS = -60;
    /** Frames delivered. */
    public volatile int frames;

    private final int frameSamples;
    private final Biquad[] hpf = { Biquad.highPass(200, 0.5412, 8000), Biquad.highPass(200, 1.3066, 8000) };
    private final Biquad cut = Biquad.peaking(350, -5, 1.0, 8000);
    private final ArrayDeque<Double> recent = new ArrayDeque<>(), voiced = new ArrayDeque<>();
    private short[] recorded = new short[0];
    private int recordedCount;
    private TargetDataLine line;
    private Thread thread;
    private volatile boolean running;
    private static final String EQ_KEY = "MicEQ.default";

    public MicInput(int frameSamples) {
        this.frameSamples = frameSamples;
        // Seven band levels, then the speech hops they were measured over.
        double[] kept = decode();
        if (kept.length == MicEQ.CENTRES.length + 1) {
            eq.priorBands = Arrays.copyOf(kept, MicEQ.CENTRES.length);
            eq.priorHops = (int) kept[MicEQ.CENTRES.length];
        }
    }

    public void start() throws LineUnavailableException {
        line = AudioSystem.getTargetDataLine(PCM8K);
        line.open(PCM8K, frameSamples * 2 * 8);
        eq.begin();
        running = true;
        line.start();
        thread = new Thread(this::run, "mic");
        thread.start();
    }

    public void stop() {
        if (!running) {
            return;
        }
        running = false;
        line.stop();
        line.close();
        try {
            thread.join(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        onStopped.run();
        if (voiceEQ && eq.measured() != null) {
            double[] m = eq.measured(), kept = Arrays.copyOf(m, m.length + 1);
            kept[m.length] = eq.memoryHops();
            Settings.PREFS.node("miceq").putByteArray(EQ_KEY, encode(kept));
        }
        if (recordFile != null && recordedCount > 0) {
            try {
                Wav.write(recordFile, Arrays.copyOf(recorded, recordedCount));
            } catch (IOException e) {
                System.err.println("could not write " + recordFile + ": " + e);
            }
        }
    }

    private void run() {
        byte[] raw = new byte[frameSamples * 2];
        while (running) {
            int got = 0;
            while (running && got < raw.length) {
                int n = line.read(raw, got, raw.length - got);
                if (n <= 0) {
                    break;
                }
                got += n;
            }
            if (got < raw.length) {
                break;
            }
            short[] frame = new short[frameSamples];
            for (int i = 0; i < frameSamples; i++) {
                float x = (short) ((raw[2 * i] & 0xFF) | raw[2 * i + 1] << 8);
                if (highPass) {
                    x = hpf[1].process(hpf[0].process(x));
                }
                if (lowMidCut && !voiceEQ) {
                    x = cut.process(x);
                }
                if (voiceEQ) {
                    x = eq.process(x / 32768f) * 32768f;
                }
                frame[i] = (short) Math.max(-32768, Math.min(32767, Math.round(x)));
            }
            measure(frame);
            eq.noiseDBFS = noiseDBFS;
            if (compress) {
                comp.thresholdDBFS = loudDBFS() + MicCompressor.HEADROOM_DB;
                comp.process(frame);
            }
            spectrum.add(frame);
            if (recordFile != null) {
                if (recordedCount + frame.length > recorded.length) {
                    recorded = Arrays.copyOf(recorded, Math.max(8000, recorded.length * 2));
                }
                System.arraycopy(frame, 0, recorded, recordedCount, frame.length);
                recordedCount += frame.length;
            }
            frames++;
            onFrame.accept(frame);
        }
    }

    /** Frame level; the noise floor is the quietest frame of the last 2 s, speech is 9 dB over it. */
    private void measure(short[] frame) {
        double sum = 0;
        for (short s : frame) {
            sum += (double) s * s;
        }
        double level = 20 * Math.log10(Math.max(Math.sqrt(sum / frame.length), 1e-3) / 32768);
        if (level > -85) {
            recent.addLast(level);
            if (recent.size() > 100) {
                recent.removeFirst();
            }
            noiseDBFS = recent.stream().min(Double::compare).orElse(-60.0);
        }
        if (level > noiseDBFS + 9) {
            levelDBFS += 0.05 * (level - levelDBFS);
            voiced.addLast(level);
            if (voiced.size() > 250) {
                voiced.removeFirst();
            }
        }
    }

    /** Loud level of normal speech (95th percentile voiced frame), or -20 until 1.5 s of speech is heard. */
    public double loudDBFS() {
        if (voiced.size() < 75) {
            return -20;
        }
        double[] v = voiced.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        return v[(int) (v.length * 0.95)];
    }

    private static byte[] encode(double[] v) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(v.length * 8);
        for (double d : v) {
            b.putDouble(d);
        }
        return b.array();
    }

    private static double[] decode() {
        byte[] raw = Settings.PREFS.node("miceq").getByteArray(EQ_KEY, new byte[0]);
        java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(raw);
        double[] v = new double[raw.length / 8];
        for (int i = 0; i < v.length; i++) {
            v[i] = b.getDouble();
        }
        return v;
    }
}
