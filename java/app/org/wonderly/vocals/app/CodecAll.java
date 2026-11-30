package org.wonderly.vocals.app;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;

import org.wonderly.awt.Packer;

/**
 * Desktop counterpart of the CodecAll SwiftUI app: the channel list on the
 * left (Add from CodecAll's presets, remove with -), and for the selected
 * channel its Channel (configuration and protocol), Connection and
 * Spectrum tabs. Layout by org.wonderly.awt.Packer.
 *
 *   java -Djava.library.path=build -cp build/codecall.jar:Packer.jar org.wonderly.vocals.app.CodecAll
 */
public final class CodecAll extends JFrame {
    private final DefaultListModel<Channel> channels = new DefaultListModel<>();
    private final JList<Channel> list = new JList<>(channels);
    private final Map<Channel, Session> sessions = new IdentityHashMap<>();
    private final CardLayout cards = new CardLayout();
    private final JPanel detail = new JPanel(cards);
    private ConnectionTab connectionTab;
    /** Settles edits before the EchoLink directory sees them, so typing does not log in per keystroke. */
    private final Timer echoLinkSync = new Timer(2000, e -> syncEchoLink());
    private final java.util.Set<Channel> echoLinkRegistered = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    private SpectrumTab spectrumTab;

    public static void main(String[] args) {
        System.setProperty("apple.laf.useScreenMenuBar", "true");
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception e) {
                // The default look and feel will do.
            }
            CodecAll app = new CodecAll();
            app.setSize(980, 760);
            app.setLocationRelativeTo(null);
            app.setVisible(true);
        });
    }

    public CodecAll() {
        super("CodecAll");
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        for (Channel c : Channel.load()) {
            channels.addElement(c);
        }
        if (channels.isEmpty() && !Settings.flag("seeded", false)) {
            // First run: the Kansas City Wide channels, one per network, and EchoLink's echo test.
            List<Channel.Preset> p = Channel.presets();
            for (int i : new int[] { 7, 0, 3, 6, 10, 8 }) {
                channels.addElement(p.get(i).make());
            }
            Settings.setFlag("seeded", true);
            save();
        }

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> l, Object v, int i, boolean sel, boolean focus) {
                JLabel c = (JLabel) super.getListCellRendererComponent(l, v, i, sel, focus);
                Session s = sessions.get(v);
                c.setIcon(s == null ? null
                        : s.status == Session.Status.CONNECTED ? StatusDot.ON
                        : s.status == Session.Status.CONNECTING || s.echoTesting || s.echoPlaying ? StatusDot.BUSY
                        : s.status == Session.Status.FAILED ? StatusDot.FAILED : null);
                c.setHorizontalTextPosition(SwingConstants.LEADING);
                c.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
                return c;
            }
        });
        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                showSelected();
            }
        });

        JPanel side = new JPanel();
        Packer sp = new Packer(side);
        JLabel title = new JLabel("Channels");
        title.setFont(title.getFont().deriveFont(java.awt.Font.BOLD));
        JButton add = new JButton("+");
        add.setToolTipText("Add a channel");
        add.addActionListener(e -> addMenu().show(add, 0, add.getHeight()));
        JButton remove = new JButton("−");
        remove.setToolTipText("Remove the selected channel");
        remove.addActionListener(e -> removeSelected());
        sp.pack(title).gridx(0).gridy(0).fillx().inset(8, 8, 4, 4);
        sp.pack(add).gridx(1).gridy(0).inset(8, 0, 4, 2);
        sp.pack(remove).gridx(2).gridy(0).inset(8, 0, 4, 8);
        sp.pack(new JScrollPane(list)).gridx(0).gridy(1).gridw(3).fillboth();
        side.setMinimumSize(new Dimension(180, 100));
        side.setPreferredSize(new Dimension(230, 100));

        JLabel empty = new JLabel("Select a channel, or add one with +", SwingConstants.CENTER);
        empty.setForeground(java.awt.Color.GRAY);
        detail.add(empty, "empty");

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, side, detail);
        split.setDividerLocation(230);
        getContentPane().add(split, BorderLayout.CENTER);

        new Timer(100, e -> refresh()).start();
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                for (Session s : sessions.values()) {
                    s.stopEcho();
                    s.disconnect();
                }
                for (Channel c : echoLinkRegistered) {
                    EchoLinkPresence.SHARED.unregister(c);
                }
                save();
                System.exit(0);
            }
        });
        if (!channels.isEmpty()) {
            list.setSelectedIndex(0);
        }
    }

    /** The Add menu: CodecAll's presets, grouped by network. */
    private JPopupMenu addMenu() {
        JPopupMenu menu = new JPopupMenu();
        Map<String, JMenu> groups = new LinkedHashMap<>();
        for (Channel.Preset p : Channel.presets()) {
            JMenuItem item = new JMenuItem(p.title);
            item.addActionListener(e -> {
                channels.addElement(p.make());
                list.setSelectedIndex(channels.size() - 1);
                save();
            });
            if (p.group == null) {
                menu.add(item);
            } else {
                groups.computeIfAbsent(p.group, g -> {
                    JMenu m = new JMenu("Add " + g + " Channel");
                    menu.add(m);
                    return m;
                }).add(item);
            }
        }
        return menu;
    }

    private void removeSelected() {
        int i = list.getSelectedIndex();
        if (i < 0) {
            return;
        }
        Session s = sessions.remove(channels.get(i));
        if (s != null) {
            s.stopEcho();
            s.disconnect();
        }
        channels.remove(i);
        echoLinkSync.restart();
        save();
    }

    private void showSelected() {
        Channel ch = list.getSelectedValue();
        connectionTab = null;
        spectrumTab = null;
        detail.removeAll();
        JLabel empty = new JLabel("Select a channel, or add one with +", SwingConstants.CENTER);
        empty.setForeground(java.awt.Color.GRAY);
        detail.add(empty, "empty");
        if (ch == null) {
            cards.show(detail, "empty");
            return;
        }
        Session s = sessions.computeIfAbsent(ch, Session::new);
        // One channel plays at a time: connecting closes the others.
        connectionTab = new ConnectionTab(s, () -> {
            for (Session other : sessions.values()) {
                if (other != s && other.isActive()) {
                    other.disconnect();
                }
            }
        });
        spectrumTab = new SpectrumTab(s);
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Channel", scroll(new ChannelTab(ch, () -> {
            list.repaint();
            save();
            echoLinkSync.restart();
        })));
        tabs.addTab("Connection", scroll(connectionTab));
        tabs.addTab("Spectrum", scroll(spectrumTab));
        detail.add(tabs, "tabs");
        cards.show(detail, "tabs");
        detail.revalidate();
    }

    private static JScrollPane scroll(JComponent c) {
        JScrollPane sp = new JScrollPane(c);
        sp.setBorder(null);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        return sp;
    }

    private void refresh() {
        if (connectionTab != null) {
            connectionTab.refresh();
        }
        if (spectrumTab != null) {
            spectrumTab.refresh();
        }
        list.repaint();
    }

    /**
     * While an EchoLink channel has a callsign and password, its account
     * stays logged in to the directory, so stations accept connections
     * from it (CodecAll's EchoLinkPresence).
     */
    private void syncEchoLink() {
        echoLinkSync.stop();
        java.util.Set<Channel> now = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (Channel c : java.util.Collections.list(channels.elements())) {
            if (c.protocol == Protocol.ECHOLINK && !c.callsign.isEmpty() && !c.password.isEmpty()) {
                EchoLinkPresence.SHARED.register(c, new EchoLinkDirectory.Account(c.host, c.callsign, c.password, c.location));
                now.add(c);
            }
        }
        for (Channel gone : echoLinkRegistered) {
            if (!now.contains(gone)) {
                EchoLinkPresence.SHARED.unregister(gone);
            }
        }
        echoLinkRegistered.clear();
        echoLinkRegistered.addAll(now);
    }

    private void save() {
        Channel.save(java.util.Collections.list(channels.elements()));
    }

    /** For tests. */
    List<Channel> channelList() { return java.util.Collections.list(channels.elements()); }
}
