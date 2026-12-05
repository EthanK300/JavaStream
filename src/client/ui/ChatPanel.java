package client.ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.SwingConstants;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;

/**
 * Right-hand chat column: scrolling message log plus an input row.
 * All methods must be called on the Swing thread.
 */
final class ChatPanel extends JPanel {

    private static final Color[] NAME_COLORS = {
        new Color(0xff7f50), new Color(0x1e90ff), new Color(0x00ff7f), new Color(0xdaa520),
        new Color(0xff69b4), new Color(0x5f9ea0), new Color(0xb22222), new Color(0x9acd32),
    };
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault());

    private final String selfId;
    private final JTextPane log = new JTextPane();
    private final StyledDocument doc = log.getStyledDocument();
    private final JScrollPane scroll;
    private final JTextField input = Theme.field(1);
    private final JButton send = Theme.button("Chat", true);

    /**
     * @param selfId this client's chat id, so its own messages can be marked
     * @param onSend receives non-blank messages the user submits
     */
    ChatPanel(String selfId, Consumer<String> onSend) {
        super(new BorderLayout());
        this.selfId = selfId;
        setBackground(Theme.PANEL);
        setPreferredSize(new Dimension(340, 0));
        setBorder(BorderFactory.createMatteBorder(0, 1, 0, 0, Theme.BORDER));

        JLabel header = Theme.label("STREAM CHAT", Theme.BOLD, Theme.TEXT);
        header.setHorizontalAlignment(SwingConstants.CENTER);
        header.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.BORDER),
                BorderFactory.createEmptyBorder(12, 0, 12, 0)));
        add(header, BorderLayout.NORTH);

        log.setEditable(false);
        log.setBackground(Theme.PANEL);
        log.setForeground(Theme.TEXT);
        log.setFont(Theme.BODY);
        log.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        // Scrolling is managed in append() so reading older messages isn't interrupted.
        ((DefaultCaret) log.getCaret()).setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        scroll = new JScrollPane(log);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getViewport().setBackground(Theme.PANEL);
        add(scroll, BorderLayout.CENTER);

        JPanel inputRow = new JPanel(new BorderLayout(6, 0));
        inputRow.setBackground(Theme.PANEL);
        inputRow.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        inputRow.add(input, BorderLayout.CENTER);
        inputRow.add(send, BorderLayout.EAST);
        add(inputRow, BorderLayout.SOUTH);

        Runnable submit = () -> {
            String text = input.getText().trim();
            if (!text.isEmpty()) {
                onSend.accept(text);
                input.setText("");
            }
        };
        input.addActionListener(e -> submit.run());
        send.addActionListener(e -> submit.run());
    }

    void appendChat(Instant time, String fromId, boolean fromStreamer, String text) {
        boolean atBottom = isScrolledToBottom();
        insert(TIME.format(time) + "  ", style(Theme.MUTED, false, false, Theme.SMALL.getSize()));
        if (fromStreamer) {
            SimpleAttributeSet badge = style(Color.WHITE, true, false, Theme.SMALL.getSize());
            StyleConstants.setBackground(badge, Theme.ACCENT);
            insert(" STREAMER ", badge);
            insert(" ", style(Theme.TEXT, false, false, Theme.BODY.getSize()));
        }
        insert(fromId, style(nameColor(fromId), true, false, Theme.BODY.getSize()));
        if (fromId.equals(selfId)) {
            insert(" (you)", style(Theme.MUTED, false, false, Theme.BODY.getSize()));
        }
        insert(": " + text + "\n", style(Theme.TEXT, false, false, Theme.BODY.getSize()));
        scrollIfNeeded(atBottom);
    }

    /** Stream text from the streamer, shown as a highlighted line. */
    void appendAnnouncement(String text) {
        boolean atBottom = isScrolledToBottom();
        insert("Announcement: ", style(Theme.ACCENT.brighter(), true, false, Theme.BODY.getSize()));
        insert(text + "\n", style(Theme.TEXT, false, false, Theme.BODY.getSize()));
        scrollIfNeeded(atBottom);
    }

    /** Status line from the app itself (joined, errors, stream ended...). */
    void appendSystem(String text) {
        boolean atBottom = isScrolledToBottom();
        insert(text + "\n", style(Theme.MUTED, false, true, Theme.BODY.getSize()));
        scrollIfNeeded(atBottom);
    }

    void setInputEnabled(boolean enabled) {
        input.setEnabled(enabled);
        send.setEnabled(enabled);
        send.setBackground(enabled ? Theme.ACCENT : Theme.INPUT);
    }

    private static Color nameColor(String id) {
        return NAME_COLORS[Math.floorMod(id.hashCode(), NAME_COLORS.length)];
    }

    private static SimpleAttributeSet style(Color color, boolean bold, boolean italic, int size) {
        SimpleAttributeSet attrs = new SimpleAttributeSet();
        StyleConstants.setForeground(attrs, color);
        StyleConstants.setBold(attrs, bold);
        StyleConstants.setItalic(attrs, italic);
        StyleConstants.setFontSize(attrs, size);
        StyleConstants.setFontFamily(attrs, Font.SANS_SERIF);
        return attrs;
    }

    private void insert(String text, SimpleAttributeSet attrs) {
        try {
            doc.insertString(doc.getLength(), text, attrs);
        } catch (BadLocationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private boolean isScrolledToBottom() {
        JScrollBar bar = scroll.getVerticalScrollBar();
        return bar.getValue() + bar.getVisibleAmount() >= bar.getMaximum() - 30;
    }

    private void scrollIfNeeded(boolean wasAtBottom) {
        if (wasAtBottom) {
            log.setCaretPosition(doc.getLength());
        }
    }
}
