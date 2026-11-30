package org.wonderly.vocals.app;

import java.awt.Color;
import java.awt.FlowLayout;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JSlider;

import org.wonderly.awt.Packer;

/**
 * The Connection tab (CodecAll's SourceDetailView): connection state,
 * transmit with the echo test and the microphone settings, audio output
 * settings, activity and last heard. refresh() is called several times a
 * second.
 */
class ConnectionTab extends JPanel {
    private final Session s;
    private final JLabel status = new JLabel("Disconnected", StatusDot.OFF, JLabel.LEADING);
    private final JButton connect = new JButton("Connect");
    private final JLabel connectNote = Section.note(" ");
    private final HoldButton talk, echo;
    private final JLabel sent = new JLabel("0"), micLevel = new JLabel("—"), compressor = new JLabel("—");
    private final JLabel txNote = Section.note(" ");
    private final JLabel decoded = new JLabel("0"), concealed = new JLabel("0"), ignored = new JLabel("0");
    private final JLabel voiceNote = Section.note(" ");
    private final JLabel talking = new JLabel("—"), location = new JLabel("—");
    private final JLabel packets = new JLabel("0"), frames = new JLabel("0"), rejected = new JLabel("0");
    private final DefaultListModel<String> heardModel = new DefaultListModel<>();

    ConnectionTab(Session s, Runnable connecting) {
        this.s = s;
        Packer pk = new Packer(this);
        int y = -1;

        Section conn = new Section("Connection");
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        bar.add(status);
        conn.row("Status", bar);
        connect.addActionListener(e -> {
            if (s.isActive()) {
                s.disconnect();
            } else {
                connecting.run();
                s.connect();
            }
            refresh();
        });
        conn.left(connect);
        conn.full(connectNote);
        pk.pack(conn).gridx(0).gridy(++y).fillx().inset(8, 8, 4, 8);

        Section tx = new Section("Transmit");
        talk = new HoldButton("Hold to Talk", down -> {
            if (down) s.startTransmit(); else s.stopTransmit();
            refresh();
        });
        echo = new HoldButton("Hold for Echo Test", down -> {
            if (down) s.startEcho(); else s.stopEcho();
            refresh();
        });
        echo.setToolTipText("Records the microphone through this mode's vocoder and plays it back on release; nothing is sent");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        buttons.add(talk);
        buttons.add(echo);
        tx.full(buttons);
        tx.row("Sent frames", sent);
        tx.row("Mic level", micLevel);
        tx.row("Mic input level", new JLabel("not adjustable from Java"));
        tx.row("Compressor", compressor);
        toggle(tx, "Mic HPF 200 Hz", Settings.TX_HIGH_PASS, true);
        JCheckBox eq = toggle(tx, "Voice EQ (learns each microphone)", Settings.TX_VOICE_EQ, true);
        JCheckBox cut = toggle(tx, "Mic cut 350 Hz (-5 dB)", Settings.TX_LOW_MID_CUT, true);
        cut.setEnabled(!eq.isSelected());
        eq.addActionListener(e -> cut.setEnabled(!eq.isSelected()));
        toggle(tx, "Mic compressor (3:1, above your normal speech)", Settings.TX_COMPRESSOR, false);
        toggle(tx, "Record transmissions (WAV in your home folder)", Settings.RECORD_TX, false);
        tx.full(txNote);
        pk.pack(tx).gridx(0).gridy(++y).fillx().inset(4, 8, 4, 8);

        Section audio = new Section("Audio");
        toggle(audio, "Mute", Settings.MUTE, false);
        toggle(audio, "HPF 180 Hz", Settings.OUT_HIGH_PASS, true);
        toggle(audio, "Cut 250 Hz (-4 dB)", Settings.OUT_LOW_MID_CUT, false);
        toggle(audio, "LPF 3 kHz", Settings.OUT_LOW_PASS, false);
        toggle(audio, "Play my own ID from other sources", Settings.PLAY_OWN, true);
        JSlider gain = new JSlider(0, 24, (int) Settings.number(Settings.OUT_GAIN, 12));
        JLabel gainText = new JLabel();
        gain.addChangeListener(e -> {
            Settings.setNumber(Settings.OUT_GAIN, gain.getValue());
            gainText.setText(String.format("+%d dB", gain.getValue()));
        });
        gainText.setText(String.format("+%d dB", gain.getValue()));
        JPanel gainRow = new JPanel();
        Packer gp = new Packer(gainRow);
        gp.pack(gain).gridx(0).gridy(0).fillx();
        gp.pack(gainText).gridx(1).gridy(0).inset(0, 8, 0, 0);
        audio.row("Output gain", gainRow);
        audio.row("Decoded frames", decoded);
        audio.row("Concealed frames", concealed);
        audio.row("Ignored frames (own)", ignored);
        audio.full(voiceNote);
        JButton tone = new JButton("Play test tone");
        tone.addActionListener(e -> s.playTestTone());
        audio.left(tone);
        pk.pack(audio).gridx(0).gridy(++y).fillx().inset(4, 8, 4, 8);

        Section activity = new Section("Activity");
        activity.row("Talking now", talking);
        activity.row("Location", location);
        activity.row("Packets", packets);
        activity.row("Radio frames", frames);
        activity.row("Rejected frames", rejected);
        pk.pack(activity).gridx(0).gridy(++y).fillx().inset(4, 8, 4, 8);

        Section heard = new Section("Last Heard");
        JList<String> heardList = new JList<>(heardModel);
        heardList.setVisibleRowCount(6);
        heardList.setOpaque(false);
        heard.full(heardList);
        pk.pack(heard).gridx(0).gridy(++y).fillx().inset(4, 8, 8, 8);
        pk.pack(new JPanel()).gridx(0).gridy(++y).filly();
        refresh();
    }

    private static JCheckBox toggle(Section sec, String title, String key, boolean def) {
        JCheckBox b = new JCheckBox(title, Settings.flag(key, def));
        b.addActionListener(e -> Settings.setFlag(key, b.isSelected()));
        return sec.full(b);
    }

    void refresh() {
        switch (s.status) {
        case CONNECTING: status.setIcon(StatusDot.BUSY); break;
        case CONNECTED: status.setIcon(StatusDot.ON); break;
        case FAILED: status.setIcon(StatusDot.FAILED); break;
        default: status.setIcon(StatusDot.OFF);
        }
        status.setText(s.statusText);
        connect.setText(s.isActive() ? "Disconnect" : "Connect");
        String why = s.cannotConnect();
        connect.setEnabled(s.isActive() || why == null);
        connectNote.setText(s.isActive() || why == null ? " " : why);

        talk.setText(s.transmitting ? "Transmitting" : "Hold to Talk");
        talk.setForeground(s.transmitting ? Color.RED : null);
        talk.setEnabled(s.transmitting || s.canTransmit());
        echo.setText(s.echoTesting ? "Recording" : s.echoPlaying ? "Playing" : "Hold for Echo Test");
        echo.setForeground(s.echoTesting ? Color.RED : null);
        echo.setEnabled(s.echoTesting || s.canEcho());
        sent.setText(Integer.toString(s.txFrames));
        MicInput mic = s.mic;
        double level = mic != null ? mic.levelDBFS : s.lastLevelDBFS;
        micLevel.setText(mic != null || s.txFrames > 0 ? String.format("%.0f dBFS", level) : "—");
        double gr = mic != null && mic.compress ? mic.comp.reductionDB : 0;
        compressor.setText(gr >= 0.5 ? String.format("-%.0f dB", gr) : "—");
        txNote.setForeground(s.txError != null ? Color.RED : Color.GRAY);
        if (s.txError != null) {
            txNote.setText(s.txError);
        } else if (!Session.VOCODER.has(s.channel.protocol.vocoder)) {
            txNote.setText("This build of the library has no \"" + s.channel.protocol.vocoder + "\" mode.");
        } else if (s.echoPlaying) {
            txNote.setText("Playing back the echo test");
        } else if (s.status == Session.Status.CONNECTED && s.txNeeds() != null) {
            txNote.setText(s.txNeeds());
        } else {
            txNote.setText(s.status == Session.Status.CONNECTED ? " " : "Connect to transmit; the echo test works any time.");
        }

        decoded.setText(Integer.toString(s.decodedFrames));
        concealed.setText(Integer.toString(s.concealedFrames));
        ignored.setText(Integer.toString(s.ignoredFrames));
        String note = s.voiceNote();
        voiceNote.setText(note == null ? " " : note);
        talking.setText(s.talker == null ? "—"
                : Session.describe(s.talker, s.talkerUser) + (s.talkerIgnored ? " (ignored)" : ""));
        location.setText(s.talkerUser == null || s.talkerUser.place.isEmpty() ? "—" : s.talkerUser.place);
        packets.setText(Integer.toString(s.packets));
        frames.setText(Integer.toString(s.radioFrames));
        rejected.setText(Integer.toString(s.rejectedFrames));
        boolean same = heardModel.size() == s.lastHeard.size();
        for (int i = 0; same && i < heardModel.size(); i++) {
            same = heardModel.get(i).equals(s.lastHeard.get(i));
        }
        if (!same) {
            heardModel.clear();
            s.lastHeard.forEach(heardModel::addElement);
        }
    }
}
