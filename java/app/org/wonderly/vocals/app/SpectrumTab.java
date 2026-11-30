package org.wonderly.vocals.app;

import java.awt.Color;
import java.awt.FlowLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;

import org.wonderly.awt.Packer;

/**
 * The Spectrum tab (CodecAll's AudioSpectrumView): the microphone spectrum
 * as the encoder gets it, with the echo test button and the level, so the
 * audio can be watched while speaking.
 */
class SpectrumTab extends JPanel {
    private final Session s;
    private final HoldButton talk, echo;
    private final JLabel level = new JLabel("—");
    private final SpectrumPanel view = new SpectrumPanel();
    private final JLabel summary = Section.note(" ");
    private final JLabel hint = Section.note("Hold for Echo Test to see the spectrum.");

    SpectrumTab(Session s) {
        this.s = s;
        Packer pk = new Packer(this);
        Section top = new Section("Microphone");
        talk = new HoldButton("Hold to Talk", down -> {
            if (down) s.startTransmit(); else s.stopTransmit();
            refresh();
        });
        echo = new HoldButton("Hold for Echo Test", down -> {
            if (down) s.startEcho(); else s.stopEcho();
            refresh();
        });
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        buttons.add(talk);
        buttons.add(echo);
        top.full(buttons);
        top.row("Mic level", level);
        pk.pack(top).gridx(0).gridy(0).fillx().inset(8, 8, 4, 8);

        Section spec = new Section("Microphone spectrum (encoder input)");
        spec.full(hint);
        spec.grow(view);
        JPanel legend = new JPanel(new FlowLayout(FlowLayout.LEADING, 10, 0));
        legend.add(swatch("Live", SpectrumPanel.LIVE));
        legend.add(swatch("Speech", SpectrumPanel.SPEECH));
        legend.add(swatch("Noise floor", SpectrumPanel.NOISE));
        spec.full(legend);
        spec.full(summary);
        pk.pack(spec).gridx(0).gridy(1).fillboth().inset(4, 8, 8, 8);
        refresh();
    }

    private static JLabel swatch(String name, Color c) {
        JLabel l = Section.note(name);
        l.setIcon(new javax.swing.Icon() {
            @Override public void paintIcon(java.awt.Component comp, java.awt.Graphics g, int x, int y) {
                g.setColor(c);
                g.fillRect(x, y + 5, 12, 2);
            }
            @Override public int getIconWidth() { return 12; }
            @Override public int getIconHeight() { return 12; }
        });
        return l;
    }

    void refresh() {
        talk.setText(s.transmitting ? "Transmitting" : "Hold to Talk");
        talk.setForeground(s.transmitting ? Color.RED : null);
        talk.setEnabled(s.transmitting || s.canTransmit());
        echo.setText(s.echoTesting ? "Recording" : s.echoPlaying ? "Playing" : "Hold for Echo Test");
        echo.setForeground(s.echoTesting ? Color.RED : null);
        echo.setEnabled(s.echoTesting || s.canEcho());
        MicInput mic = s.mic;
        SpectrumAnalyzer.Snapshot snap = mic != null ? mic.spectrum.snapshot() : s.lastSpectrum;
        level.setText(mic != null ? String.format("%.0f dBFS", mic.levelDBFS)
                : s.txFrames > 0 ? String.format("%.0f dBFS", s.lastLevelDBFS) : "—");
        hint.setVisible(snap == null);
        if (snap != null) {
            view.show(snap);
            summary.setText(view.summary());
        }
    }
}
