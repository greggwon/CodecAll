package org.wonderly.vocals.app;

import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

import org.wonderly.awt.Packer;
import org.wonderly.vocals.Vocoder;
import org.wonderly.vocals.VoiceEncoder;

/**
 * The Channel tab: the channel's configuration (CodecAll's SourceFields and
 * Login sections) and what the protocol is: the air interface, the
 * network transport, the framing and the vocoder, with the vocoder's frame
 * size and bit rate from the library.
 */
class ChannelTab extends JPanel {
    private final Channel ch;
    private final Runnable changed;

    ChannelTab(Channel ch, Runnable changed) {
        this.ch = ch;
        this.changed = changed;
        Packer pk = new Packer(this);
        int y = -1;

        Protocol p = ch.protocol;
        Section config = new Section(p.label + " configuration");
        field(config, p.idLabel, () -> ch.id, v -> ch.id = v);
        field(config, "Host", () -> ch.host, v -> ch.host = v);
        number(config, "Port", () -> (long) ch.port, v -> ch.port = (int) (long) v);
        switch (p) {
        case DMR:
            number(config, "Talkgroup", () -> ch.talkgroup, v -> ch.talkgroup = v);
            break;
        case NXDN:
            number(config, "NXDN ID (for TX)", () -> ch.radioID, v -> ch.radioID = v);
            break;
        case P25:
            // P25 radio IDs are DMR IDs.
            number(config, "DMR ID (for TX)", () -> ch.radioID, v -> ch.radioID = v);
            break;
        case DSTAR:
            field(config, "Module", () -> ch.module, v -> ch.module = v);
            break;
        case ECHOLINK:
            field(config, "Location", () -> ch.location, v -> ch.location = v);
            break;
        default:
            break;
        }
        field(config, "Callsign", () -> ch.callsign, v -> ch.callsign = v.toUpperCase());
        if (p == Protocol.DMR || p == Protocol.ECHOLINK) {
            javax.swing.JPasswordField pw = config.row(p == Protocol.DMR ? "Hotspot password" : "EchoLink password",
                    new javax.swing.JPasswordField(ch.password, 24));
            pw.getDocument().addDocumentListener(new Edit(() -> {
                ch.password = new String(pw.getPassword());
                changed.run();
            }));
            config.full(Section.note("Kept only while the app runs; it is not saved."));
        }
        pk.pack(config).gridx(0).gridy(++y).fillx().inset(8, 8, 4, 8);

        Section proto = new Section("Protocol");
        proto.row("Air interface", Section.note(p.air));
        if (Session.VOCODER.has(p.vocoder)) {
            try (VoiceEncoder e = Session.VOCODER.encoder(p.vocoder)) {
                int bits = e.frameBits(), n = e.frameSamples();
                proto.row("Vocoder mode", Section.note(String.format("\"%s\": %d bits per %d ms frame, %d bit/s",
                        p.vocoder, bits, n * 1000 / Vocoder.SAMPLE_RATE, bits * Vocoder.SAMPLE_RATE / n)));
            }
        } else {
            proto.row("Vocoder mode", Section.note("\"" + p.vocoder + "\": not in this build of the library"
                    + (p.vocoder.startsWith("hr") ? " (build with HR=1)" : "")));
        }
        proto.full(Section.note("Voice"));
        proto.text(p.voice);
        proto.full(Section.note("Network transport"));
        proto.text(p.transport);
        proto.full(Section.note("Framing"));
        proto.text(p.framing);
        pk.pack(proto).gridx(0).gridy(++y).fillx().inset(4, 8, 4, 8);

        if (p != Protocol.P25) {
            Section link = new Section("Link");
            link.text("The network link for this protocol has not been ported to the Java app yet (P25 has): "
                    + "the echo test and the audio settings work, connecting does not.");
            pk.pack(link).gridx(0).gridy(++y).fillx().inset(4, 8, 8, 8);
        }
        pk.pack(new JPanel()).gridx(0).gridy(++y).filly();
    }

    private void field(Section s, String label, Supplier<String> get, Consumer<String> set) {
        JTextField f = s.row(label, new JTextField(get.get(), 24));
        f.getDocument().addDocumentListener(new Edit(() -> {
            set.accept(f.getText().trim());
            changed.run();
        }));
    }

    private void number(Section s, String label, Supplier<Long> get, Consumer<Long> set) {
        JTextField f = s.row(label, new JTextField(Long.toString(get.get()), 12));
        f.getDocument().addDocumentListener(new Edit(() -> {
            try {
                set.accept(Long.parseLong(f.getText().trim()));
                changed.run();
            } catch (NumberFormatException e) {
                // Keep the last good value while typing.
            }
        }));
    }

    /** Any change to a text field. */
    private static final class Edit implements DocumentListener {
        private final Runnable r;

        Edit(Runnable r) { this.r = r; }

        @Override public void insertUpdate(DocumentEvent e) { r.run(); }
        @Override public void removeUpdate(DocumentEvent e) { r.run(); }
        @Override public void changedUpdate(DocumentEvent e) { r.run(); }
    }
}
