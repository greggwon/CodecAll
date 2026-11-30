package org.wonderly.vocals.example;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.view.MotionEvent;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import org.wonderly.vocals.Vocals;

import java.util.Arrays;
import java.util.Random;

/**
 * Echo test for the vocals codecs: hold the button and talk, let go, and
 * hear yourself back through the chosen mode. The bit error slider flips
 * channel bits at random, to hear what the FEC modes (imbe144, dstar,
 * hr72) put right. "Play original" plays the uncoded recording.
 */
public class MainActivity extends Activity {
    private static final int MAX_SECONDS = 30;

    private int[] modes;
    private Spinner modeList;
    private SeekBar berBar;
    private TextView berLabel;
    private TextView status;
    private Button talk;
    private Button original;

    private volatile boolean recording;
    private Thread recorder;
    private short[] recorded = new short[0];
    private AudioTrack player;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        modes = Vocals.modes();

        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("vocals codec echo test");
        title.setTextSize(22);
        root.addView(title);

        String[] labels = new String[modes.length];
        for (int i = 0; i < modes.length; i++) {
            try (Vocals.Encoder e = new Vocals.Encoder(modes[i])) {
                int bits = e.frameBits();
                labels[i] = Vocals.modeName(modes[i]) + "  " + bits + " bits, "
                        + bits * Vocals.SAMPLE_RATE / e.frameSamples() + " bit/s";
            }
        }
        modeList = new Spinner(this);
        modeList.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, labels));
        root.addView(modeList);

        berLabel = new TextView(this);
        root.addView(berLabel);
        berBar = new SeekBar(this);
        berBar.setMax(50); // tenths of a percent: 0 to 5%
        berBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) { showBer(); }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        root.addView(berBar);
        showBer();

        talk = new Button(this);
        talk.setText("Hold to talk");
        talk.setOnTouchListener((v, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                startRecording();
            } else if (ev.getAction() == MotionEvent.ACTION_UP || ev.getAction() == MotionEvent.ACTION_CANCEL) {
                stopRecording();
                v.performClick();
            }
            return true;
        });
        root.addView(talk);

        original = new Button(this);
        original.setText("Play original");
        original.setEnabled(false);
        original.setOnClickListener(v -> play(recorded));
        root.addView(original);

        status = new TextView(this);
        status.setPadding(0, pad, 0, 0);
        status.setText(modes.length + " modes in this build.");
        root.addView(status);

        setContentView(root);
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, 1);
        }
    }

    private double ber() { return berBar.getProgress() / 1000.0; }

    private void showBer() {
        berLabel.setText(String.format("Bit errors: %.1f%%", ber() * 100));
    }

    private void startRecording() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status.setText("Microphone permission is needed.");
            requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, 1);
            return;
        }
        int min = AudioRecord.getMinBufferSize(Vocals.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) {
            status.setText("This device cannot record at 8 kHz.");
            return;
        }
        AudioRecord rec = new AudioRecord(MediaRecorder.AudioSource.MIC, Vocals.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 3200));
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            rec.release();
            status.setText("Could not open the microphone.");
            return;
        }
        stopPlayer();
        recording = true;
        status.setText("Recording...");
        recorder = new Thread(() -> {
            short[] all = new short[MAX_SECONDS * Vocals.SAMPLE_RATE];
            short[] chunk = new short[800];
            int n = 0;
            rec.startRecording();
            while (recording && n < all.length) {
                int got = rec.read(chunk, 0, Math.min(chunk.length, all.length - n));
                if (got <= 0) break;
                System.arraycopy(chunk, 0, all, n, got);
                n += got;
            }
            rec.stop();
            rec.release();
            recorded = Arrays.copyOf(all, n);
        });
        recorder.start();
    }

    private void stopRecording() {
        if (!recording) return;
        recording = false;
        try {
            recorder.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        original.setEnabled(recorded.length > 0);
        int mode = modes[modeList.getSelectedItemPosition()];
        double ber = ber();
        short[] pcm = recorded.clone();
        talk.setEnabled(false);
        new Thread(() -> {
            String result = code(mode, pcm, ber);
            runOnUiThread(() -> {
                status.setText(result);
                talk.setEnabled(true);
                play(pcm);
            });
        }).start();
    }

    /**
     * Encodes pcm frame by frame through mode, flips bits at rate ber,
     * decodes back into pcm, and describes what happened.
     */
    private static String code(int mode, short[] pcm, double ber) {
        try (Vocals.Encoder enc = new Vocals.Encoder(mode);
             Vocals.Decoder dec = new Vocals.Decoder(mode)) {
            enc.link(dec); // needed only by the "model" mode
            int n = enc.frameSamples();
            byte[] bits = new byte[Math.max(enc.frameBits(), 1)];
            Random random = new Random(1);
            int frames = 0, flipped = 0, corrected = 0, concealed = 0;
            long start = System.nanoTime();
            int pos = 0;
            for (; pos + n <= pcm.length; pos += n) {
                enc.encode(pcm, pos, bits);
                for (int i = 0; i < enc.frameBits(); i++) {
                    if (random.nextDouble() < ber) {
                        bits[i] ^= 1;
                        flipped++;
                    }
                }
                int r = dec.decode(bits, pcm, pos);
                if (r < 0) concealed++; else corrected += r;
                frames++;
            }
            Arrays.fill(pcm, pos, pcm.length, (short) 0);
            double ms = (System.nanoTime() - start) / 1e6;
            StringBuilder s = new StringBuilder();
            s.append(String.format("%s: %d frames of %d bits, %.1f s of audio coded in %.0f ms.",
                    Vocals.modeName(mode), frames, enc.frameBits(), pcm.length / (double) Vocals.SAMPLE_RATE, ms));
            if (ber > 0) {
                s.append(String.format("\n%d bits flipped, %d corrected, %d frames concealed.",
                        flipped, corrected, concealed));
            }
            return s.toString();
        }
    }

    private void play(short[] pcm) {
        if (pcm.length == 0) return;
        stopPlayer();
        player = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(Vocals.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.length * 2)
                .build();
        player.write(pcm, 0, pcm.length);
        player.play();
    }

    private void stopPlayer() {
        if (player != null) {
            player.release();
            player = null;
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        stopRecording();
        stopPlayer();
    }
}
