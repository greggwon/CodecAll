/*
 * EchoTest - desktop Java example of the vocals codecs (Linux, Windows,
 * macOS): talk into the microphone and hear yourself back through any mode,
 * or code a WAV file. Uses the Java binding (org.wonderly.vocals.Vocals)
 * and javax.sound.sampled.
 *
 *   java -Djava.library.path=build -jar build/vocals.jar list
 *   java -Djava.library.path=build -jar build/vocals.jar echo MODE [SECONDS] [--ber RATE]
 *   java -Djava.library.path=build -jar build/vocals.jar file MODE IN.wav OUT.wav [--ber RATE]
 *
 * --ber flips each channel bit with probability RATE, to hear what the
 * mode's FEC (imbe144, dstar, hr72) puts right.
 */
import org.wonderly.vocals.Vocals;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;
import javax.sound.sampled.UnsupportedAudioFileException;

public class EchoTest {
    private static final AudioFormat PCM8K = new AudioFormat(Vocals.SAMPLE_RATE, 16, 1, true, false);

    public static void main(String[] argv) throws Exception {
        double ber = 0;
        List<String> args = new ArrayList<>();
        for (int i = 0; i < argv.length; i++) {
            if (argv[i].equals("--ber") && i + 1 < argv.length) {
                ber = Double.parseDouble(argv[++i]);
            } else {
                args.add(argv[i]);
            }
        }
        if (args.size() >= 1 && args.get(0).equals("list")) {
            list();
        } else if (args.size() >= 2 && args.get(0).equals("echo")) {
            echo(mode(args.get(1)), args.size() >= 3 ? Integer.parseInt(args.get(2)) : 5, ber);
        } else if (args.size() == 4 && args.get(0).equals("file")) {
            short[] pcm = readWav(new File(args.get(2)));
            code(mode(args.get(1)), pcm, ber);
            writeWav(new File(args.get(3)), pcm);
        } else {
            System.err.println("usage: EchoTest list | echo MODE [SECONDS] [--ber RATE]"
                    + " | file MODE IN.wav OUT.wav [--ber RATE]");
            System.exit(2);
        }
    }

    /** Every mode this build of the library has, with its frame size and rate. */
    private static void list() {
        System.out.printf("%-8s %6s %8s %9s%n", "mode", "bits", "samples", "bit/s");
        for (int m : Vocals.modes()) {
            try (Vocals.Encoder e = new Vocals.Encoder(m)) {
                System.out.printf("%-8s %6d %8d %9d%n", Vocals.modeName(m), e.frameBits(), e.frameSamples(),
                        e.frameBits() * Vocals.SAMPLE_RATE / e.frameSamples());
            }
        }
    }

    private static int mode(String name) {
        for (int m : Vocals.modes()) {
            if (Vocals.modeName(m).equals(name)) {
                return m;
            }
        }
        System.err.println("mode '" + name + "' is not in this build (try: list)");
        System.exit(1);
        return -1;
    }

    /** Encodes and decodes pcm in place through mode, flipping bits at rate ber. */
    private static void code(int mode, short[] pcm, double ber) {
        try (Vocals.Encoder enc = new Vocals.Encoder(mode);
             Vocals.Decoder dec = new Vocals.Decoder(mode)) {
            enc.link(dec); // needed only by the "model" mode
            int n = enc.frameSamples(), nb = enc.frameBits();
            byte[] bits = new byte[Math.max(nb, 1)];
            Random random = new Random(1);
            double in = level(pcm);
            int frames = 0, flipped = 0, corrected = 0, concealed = 0, pos = 0;
            for (; pos + n <= pcm.length; pos += n) {
                enc.encode(pcm, pos, bits);
                for (int i = 0; i < nb; i++) {
                    if (random.nextDouble() < ber) {
                        bits[i] ^= 1;
                        flipped++;
                    }
                }
                int r = dec.decode(bits, pcm, pos);
                if (r < 0) concealed++; else corrected += r;
                frames++;
            }
            for (; pos < pcm.length; pos++) {
                pcm[pos] = 0;
            }
            System.out.printf("%s: %d frames of %d bits (%d bit/s)", Vocals.modeName(mode), frames, nb,
                    nb * Vocals.SAMPLE_RATE / n);
            if (ber > 0) {
                System.out.printf("; %d bits flipped, %d corrected, %d frames concealed", flipped, corrected, concealed);
            }
            System.out.printf("%nlevel in %.1f dBFS, out %.1f dBFS%n", in, level(pcm));
            if (in < -80) {
                System.out.println("the recording is silent: is microphone access allowed for this terminal?");
            }
        }
    }

    /** RMS level, dBFS. */
    private static double level(short[] pcm) {
        double sum = 0;
        for (short s : pcm) {
            sum += (double) s * s;
        }
        return 10 * Math.log10(sum / Math.max(pcm.length, 1) / (32768.0 * 32768.0) + 1e-12);
    }

    private static void echo(int mode, int seconds, double ber) throws LineUnavailableException {
        byte[] raw = new byte[seconds * Vocals.SAMPLE_RATE * 2];
        TargetDataLine mic = AudioSystem.getTargetDataLine(PCM8K);
        mic.open(PCM8K);
        System.out.println("recording " + seconds + " s: talk now...");
        mic.start();
        for (int got = 0; got < raw.length; ) {
            got += mic.read(raw, got, raw.length - got);
        }
        mic.close();

        short[] pcm = new short[raw.length / 2];
        ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm);
        code(mode, pcm, ber);
        ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm);

        SourceDataLine speaker = AudioSystem.getSourceDataLine(PCM8K);
        speaker.open(PCM8K);
        speaker.start();
        System.out.println("playing back...");
        speaker.write(raw, 0, raw.length);
        speaker.drain();
        speaker.close();
    }

    /** 8 kHz mono 16-bit PCM WAV only. */
    private static short[] readWav(File f) throws IOException, UnsupportedAudioFileException {
        try (AudioInputStream in = AudioSystem.getAudioInputStream(f)) {
            AudioFormat fmt = in.getFormat();
            if (fmt.getSampleRate() != Vocals.SAMPLE_RATE || fmt.getChannels() != 1 || fmt.getSampleSizeInBits() != 16
                    || fmt.getEncoding() != AudioFormat.Encoding.PCM_SIGNED || fmt.isBigEndian()) {
                throw new IOException(f + ": need 8 kHz mono 16-bit PCM, not " + fmt);
            }
            java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) {
                all.write(buf, 0, n);
            }
            byte[] raw = all.toByteArray();
            short[] pcm = new short[raw.length / 2];
            ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm);
            return pcm;
        }
    }

    private static void writeWav(File f, short[] pcm) throws IOException {
        byte[] raw = new byte[pcm.length * 2];
        ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm);
        AudioInputStream out = new AudioInputStream(new ByteArrayInputStream(raw), PCM8K, pcm.length);
        AudioSystem.write(out, AudioFileFormat.Type.WAVE, f);
    }
}
