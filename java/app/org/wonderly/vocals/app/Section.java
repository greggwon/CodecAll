package org.wonderly.vocals.app;

import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.UIManager;

import org.wonderly.awt.Packer;

/**
 * A titled group of rows, as a SwiftUI Form section: label on the left and
 * its value on the right (LabeledContent), or one component across.
 */
class Section extends JPanel {
    private final Packer pk = new Packer(this);
    private int y = -1;

    Section(String title) {
        setBorder(BorderFactory.createCompoundBorder(BorderFactory.createTitledBorder(title),
                BorderFactory.createEmptyBorder(2, 6, 4, 6)));
    }

    /** A label and its value. */
    <T extends JComponent> T row(String label, T value) {
        pk.pack(new JLabel(label)).gridx(0).gridy(++y).west().inset(3, 0, 3, 12);
        pk.pack(value).gridx(1).gridy(y).fillx().inset(3, 0, 3, 0);
        return value;
    }

    /** One component across both columns. */
    <T extends Component> T full(T c) {
        pk.pack(c).gridx(0).gridy(++y).gridw(2).fillx().inset(3, 0, 3, 0);
        return c;
    }

    /** One component at its own size, on the left (a button). */
    <T extends Component> T left(T c) {
        pk.pack(c).gridx(0).gridy(++y).gridw(2).west().inset(3, 0, 3, 0);
        return c;
    }

    /** One component across both columns that takes the spare height too. */
    <T extends Component> T grow(T c) {
        pk.pack(c).gridx(0).gridy(++y).gridw(2).fillboth().inset(3, 0, 3, 0);
        return c;
    }

    /** Wrapped, read-only text across both columns. */
    JTextArea text(String s) {
        JTextArea t = new JTextArea(s);
        t.setEditable(false);
        t.setLineWrap(true);
        t.setWrapStyleWord(true);
        t.setOpaque(false);
        t.setBorder(null);
        t.setFont(UIManager.getFont("Label.font"));
        return full(t);
    }

    /** A small grey note across both columns. */
    static JLabel note(String s) {
        JLabel l = new JLabel(s);
        l.setFont(l.getFont().deriveFont(Font.PLAIN, l.getFont().getSize2D() - 1));
        l.setForeground(Color.GRAY);
        return l;
    }
}
