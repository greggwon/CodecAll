package org.wonderly.vocals.app;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import javax.swing.JComponent;
import javax.swing.UIManager;

/**
 * The microphone spectrum from 0 Hz to the 4 kHz Nyquist limit (CodecAll's
 * SpectrumView.swift): live, speech average and noise floor, -100 to
 * 0 dBFS per bin. The band from 3.4 kHz up is shaded: the resampler's
 * transition band, where anything left over folds back from above 4 kHz.
 */
class SpectrumPanel extends JComponent {
    static final Color LIVE = new Color(0x0A84FF), SPEECH = Color.ORANGE, NOISE = Color.GRAY;
    private static final float TOP = 0, BOTTOM = -100;
    private static final double NYQUIST = 4000, NEAR_NYQUIST = 3400;
    private SpectrumAnalyzer.Snapshot spectrum;

    SpectrumPanel() {
        setPreferredSize(new Dimension(520, 200));
    }

    void show(SpectrumAnalyzer.Snapshot s) {
        spectrum = s;
        repaint();
    }

    /** Speech and noise in the voice band and near Nyquist. */
    String summary() {
        if (spectrum == null) {
            return "";
        }
        float n = SpectrumAnalyzer.band(spectrum.noise, 300, 3400), nn = SpectrumAnalyzer.band(spectrum.noise, NEAR_NYQUIST, NYQUIST);
        if (spectrum.speechHops == 0) {
            return String.format("noise %.0f dBFS, 3.4-4 kHz %.0f", n, nn);
        }
        float s = SpectrumAnalyzer.band(spectrum.speech, 300, 3400), sn = SpectrumAnalyzer.band(spectrum.speech, NEAR_NYQUIST, NYQUIST);
        return String.format("300-3400 Hz: speech %.0f, noise %.0f (SNR %.0f)   3.4-4 kHz: speech %.0f, noise %.0f",
                s, n, s - n, sn, nn);
    }

    @Override
    protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        int w = getWidth(), h = getHeight();
        Color bg = UIManager.getColor("Panel.background"), fg = UIManager.getColor("Label.foreground");
        g.setColor(blend(bg, fg, 0.06f));
        g.fillRoundRect(0, 0, w, h, 8, 8);
        g.setColor(new Color(255, 0, 0, 20));
        g.fillRect(x(NEAR_NYQUIST, w), 0, w - x(NEAR_NYQUIST, w), h);
        Color grid = blend(bg, fg, 0.2f);
        g.setColor(grid);
        for (double hz = 500; hz < NYQUIST; hz += 500) {
            g.drawLine(x(hz, w), 0, x(hz, w), h);
        }
        for (float db = -20; db > BOTTOM; db -= 20) {
            g.drawLine(0, y(db, h), w, y(db, h));
        }
        g.setColor(blend(bg, fg, 0.6f));
        g.setFont(g.getFont().deriveFont(10f));
        for (int k = 1; k <= 3; k++) {
            g.drawString(k + " kHz", x(k * 1000, w) - 14, h - 4);
        }
        for (float db = -20; db > BOTTOM; db -= 20) {
            g.drawString(Integer.toString((int) db), 4, y(db, h) - 3);
        }
        if (spectrum != null) {
            curve(g, spectrum.noise, NOISE, 1f, w, h);
            curve(g, spectrum.speech, SPEECH, 1.5f, w, h);
            curve(g, spectrum.live, LIVE, 1f, w, h);
        }
        g.dispose();
    }

    private void curve(Graphics2D g, float[] c, Color color, float width, int w, int h) {
        Path2D.Float p = new Path2D.Float();
        for (int k = 0; k < c.length; k++) {
            float px = (float) (k * SpectrumAnalyzer.HZ_PER_BIN / NYQUIST * w), py = y(c[k], h);
            if (k == 0) p.moveTo(px, py); else p.lineTo(px, py);
        }
        g.setColor(color);
        g.setStroke(new BasicStroke(width));
        g.draw(p);
    }

    private static int x(double hz, int w) { return (int) (hz / NYQUIST * w); }

    private static int y(float db, int h) {
        return (int) ((TOP - Math.max(Math.min(db, TOP), BOTTOM)) / (TOP - BOTTOM) * h);
    }

    private static Color blend(Color a, Color b, float t) {
        if (a == null || b == null) {
            return Color.LIGHT_GRAY;
        }
        return new Color(Math.round(a.getRed() + (b.getRed() - a.getRed()) * t),
                Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * t),
                Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * t));
    }
}
