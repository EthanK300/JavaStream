package client.ui;

import java.awt.Color;
import java.awt.Cursor;
import java.awt.Font;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTextField;

/** Dark Twitch-like palette and small component factories. */
final class Theme {

    static final Color BACKGROUND = new Color(0x0e0e10);
    static final Color PANEL = new Color(0x18181b);
    static final Color SURFACE = new Color(0x1f1f23);
    static final Color INPUT = new Color(0x2a2a2d);
    static final Color BORDER = new Color(0x35353b);
    static final Color TEXT = new Color(0xefeff1);
    static final Color MUTED = new Color(0xadadb8);
    static final Color ACCENT = new Color(0x9147ff);
    static final Color LIVE = new Color(0xeb0400);
    static final Color DISABLED = new Color(0x53535f);

    static final Font BODY = new Font(Font.SANS_SERIF, Font.PLAIN, 13);
    static final Font BOLD = BODY.deriveFont(Font.BOLD);
    static final Font SMALL = BODY.deriveFont(11f);
    static final Font TITLE = new Font(Font.SANS_SERIF, Font.BOLD, 20);

    private Theme() {}

    static JLabel label(String text, Font font, Color color) {
        JLabel label = new JLabel(text);
        label.setFont(font);
        label.setForeground(color);
        return label;
    }

    /** Small filled tag, e.g. the role badge. */
    static JLabel badge(String text, Color background) {
        JLabel label = label(text, SMALL.deriveFont(Font.BOLD), Color.WHITE);
        label.setOpaque(true);
        label.setBackground(background);
        label.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        return label;
    }

    /** @param primary filled accent colour; otherwise a neutral button */
    static JButton button(String text, boolean primary) {
        JButton button = new JButton(text);
        button.setFont(BOLD);
        button.setForeground(Color.WHITE);
        button.setBackground(primary ? ACCENT : INPUT);
        button.setFocusPainted(false);
        button.setBorder(BorderFactory.createEmptyBorder(7, 14, 7, 14));
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        return button;
    }

    static JTextField field(int columns) {
        JTextField field = new JTextField(columns);
        field.setFont(BODY);
        field.setBackground(INPUT);
        field.setForeground(TEXT);
        field.setCaretColor(TEXT);
        field.setDisabledTextColor(DISABLED);
        field.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createEmptyBorder(6, 8, 6, 8)));
        return field;
    }
}
