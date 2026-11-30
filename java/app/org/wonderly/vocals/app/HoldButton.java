package org.wonderly.vocals.app;

import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.Consumer;
import javax.swing.JButton;

/** Hold to talk: calls changed(true) on press and changed(false) on release. */
class HoldButton extends JButton {
    private boolean down;

    HoldButton(String title, Consumer<Boolean> changed) {
        super(title);
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (isEnabled() && !down) {
                    down = true;
                    changed.accept(true);
                }
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                if (down) {
                    down = false;
                    changed.accept(false);
                }
            }
        });
    }
}
