package org.wonderly.vocals.app;

import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.Icon;

/** A coloured dot for a connection's state. */
final class StatusDot implements Icon {
    static final StatusDot OFF = new StatusDot(Color.GRAY), BUSY = new StatusDot(Color.ORANGE),
            ON = new StatusDot(new Color(0x2EAD4B)), FAILED = new StatusDot(Color.RED);
    private final Color color;

    private StatusDot(Color color) { this.color = color; }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setColor(color);
        g2.fillOval(x + 1, y + 1, 8, 8);
        g2.dispose();
    }

    @Override
    public int getIconWidth() { return 10; }

    @Override
    public int getIconHeight() { return 10; }
}
