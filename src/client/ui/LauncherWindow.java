package client.ui;

import client.session.ClientRole;
import common.cli.ArgParser;
import common.protocol.StreamCode;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

/**
 * Start screen shown when the command line doesn't say what to do:
 * start a stream, or watch one by code, on a chosen server.
 *
 * <p>The caller loops on {@link #awaitChoice()}, tries to connect, and either
 * calls {@link #close()} on success or {@link #showError} so the user can retry.
 */
public final class LauncherWindow {

    /** What the user picked. {@code code} is null for a streamer who wants a generated one. */
    public record Choice(ClientRole role, String code, String host, int port) {}

    private final BlockingQueue<Optional<Choice>> choices = new LinkedBlockingQueue<>();
    private volatile boolean closedByUser;

    private final JFrame frame = new JFrame("JavaStream");
    private final JTextField streamCode = Theme.field(10);
    private final JTextField watchCode = Theme.field(10);
    private final JTextField host = Theme.field(14);
    private final JTextField port = Theme.field(5);
    private final JButton goLive = Theme.button("Go live", true);
    private final JButton watch = Theme.button("Watch", true);
    private final JLabel status = Theme.label(" ", Theme.BODY, Theme.MUTED);
    private JTextField lastCodeField = watchCode;

    private LauncherWindow(String defaultHost, int defaultPort, ClientRole focus) {
        host.setText(defaultHost);
        port.setText(Integer.toString(defaultPort));

        JPanel root = new JPanel();
        root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS));
        root.setBackground(Theme.BACKGROUND);
        root.setBorder(BorderFactory.createEmptyBorder(28, 32, 24, 32));

        root.add(left(Theme.label("JavaStream", Theme.TITLE.deriveFont(30f), Theme.TEXT)));
        root.add(left(Theme.label("Stream a video to your friends, or watch theirs.", Theme.BODY, Theme.MUTED)));
        root.add(Box.createVerticalStrut(22));

        JPanel cards = new JPanel(new GridLayout(1, 2, 16, 0));
        cards.setOpaque(false);
        cards.setAlignmentX(Component.LEFT_ALIGNMENT);
        cards.add(card("Start streaming",
                "Pick a room code for viewers to join, or leave it blank for a random one.",
                "Room code (optional)", streamCode, goLive));
        cards.add(card("Watch a stream",
                "Enter the room code the streamer shared with you.",
                "Room code", watchCode, watch));
        root.add(cards);
        root.add(Box.createVerticalStrut(18));

        JPanel server = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        server.setOpaque(false);
        server.setAlignmentX(Component.LEFT_ALIGNMENT);
        server.add(Theme.label("Server", Theme.BOLD, Theme.MUTED));
        server.add(host);
        server.add(Theme.label(":", Theme.BOLD, Theme.MUTED));
        server.add(port);
        root.add(server);
        root.add(Box.createVerticalStrut(12));
        root.add(left(status));

        goLive.addActionListener(e -> submit(ClientRole.STREAMER));
        streamCode.addActionListener(e -> submit(ClientRole.STREAMER));
        watch.addActionListener(e -> submit(ClientRole.VIEWER));
        watchCode.addActionListener(e -> submit(ClientRole.VIEWER));

        frame.setContentPane(root);
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                closedByUser = true;
                choices.offer(Optional.empty());
                frame.dispose();
            }
        });
        frame.pack();
        frame.setResizable(false);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        (focus == ClientRole.VIEWER ? watchCode : streamCode).requestFocusInWindow();
    }

    /** Builds and shows the launcher on the Swing thread. */
    public static LauncherWindow open(String defaultHost, int defaultPort, ClientRole focus) throws Exception {
        LauncherWindow[] holder = new LauncherWindow[1];
        SwingUtilities.invokeAndWait(() -> holder[0] = new LauncherWindow(defaultHost, defaultPort, focus));
        return holder[0];
    }

    /**
     * Blocks until the user picks an option.
     * @return the choice, or null if the user closed the launcher
     */
    public Choice awaitChoice() throws InterruptedException {
        return choices.take().orElse(null);
    }

    /** True once the user has closed the window, even mid-connect. */
    public boolean isClosedByUser() {
        return closedByUser;
    }

    /** Shows why the last attempt failed and re-enables the form. */
    public void showError(String message) {
        SwingUtilities.invokeLater(() -> {
            setBusy(false);
            status.setForeground(Theme.LIVE.brighter());
            status.setText(message);
            lastCodeField.requestFocusInWindow();
            lastCodeField.selectAll();
        });
    }

    public void close() {
        SwingUtilities.invokeLater(frame::dispose);
    }

    private JPanel card(String title, String description, String fieldLabel, JTextField field, JButton button) {
        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBackground(Theme.SURFACE);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.BORDER),
                BorderFactory.createEmptyBorder(16, 16, 16, 16)));

        card.add(left(Theme.label(title, Theme.BOLD.deriveFont(16f), Theme.TEXT)));
        card.add(Box.createVerticalStrut(6));
        JLabel desc = Theme.label("<html><body style='width:190px'>" + description + "</body></html>",
                Theme.SMALL.deriveFont(Font.PLAIN, 12f), Theme.MUTED);
        card.add(left(desc));
        card.add(Box.createVerticalStrut(14));
        card.add(left(Theme.label(fieldLabel, Theme.SMALL.deriveFont(Font.BOLD), Theme.MUTED)));
        card.add(Box.createVerticalStrut(4));
        card.add(fill(field));
        card.add(Box.createVerticalGlue());
        card.add(Box.createVerticalStrut(12));
        card.add(fill(button));
        return card;
    }

    private static JComponent left(JComponent component) {
        component.setAlignmentX(Component.LEFT_ALIGNMENT);
        return component;
    }

    private static JComponent fill(JComponent component) {
        component.setAlignmentX(Component.LEFT_ALIGNMENT);
        component.setMaximumSize(new Dimension(Integer.MAX_VALUE, component.getPreferredSize().height));
        return component;
    }

    private void submit(ClientRole role) {
        lastCodeField = role == ClientRole.STREAMER ? streamCode : watchCode;
        String rawCode = lastCodeField.getText().trim();
        String code = null;
        if (!rawCode.isEmpty()) {
            Optional<String> parsed = StreamCode.parse(rawCode);
            if (parsed.isEmpty()) {
                showError("Room codes are " + StreamCode.describeRule() + ".");
                return;
            }
            code = parsed.get();
        } else if (role == ClientRole.VIEWER) {
            showError("Enter the room code you want to watch.");
            return;
        }

        String serverHost;
        int serverPort;
        try {
            serverHost = ArgParser.parseHost("Server address", host.getText());
            serverPort = ArgParser.parseInt("Server port", port.getText(), 1, 65535);
        } catch (IllegalArgumentException ex) {
            showError(ex.getMessage());
            return;
        }

        setBusy(true);
        status.setForeground(Theme.MUTED);
        status.setText("Connecting to " + serverHost + ":" + serverPort + "…");
        choices.offer(Optional.of(new Choice(role, code, serverHost, serverPort)));
    }

    private void setBusy(boolean busy) {
        for (JComponent c : new JComponent[] {streamCode, watchCode, host, port, goLive, watch}) {
            c.setEnabled(!busy);
        }
        goLive.setBackground(busy ? Theme.INPUT : Theme.ACCENT);
        watch.setBackground(busy ? Theme.INPUT : Theme.ACCENT);
    }
}
