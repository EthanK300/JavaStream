package client.ui;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JPanel;

/**
 * Letterboxed video surface with an optional centred caption ("Paused", ...).
 * {@link #showFrame} may be called from any thread; repaint() coalesces, so a
 * slow UI does not queue every frame.
 */
final class VideoPanel extends JPanel {

    private final AtomicReference<BufferedImage> image = new AtomicReference<>();
    private volatile String caption;

    VideoPanel() {
        setBackground(Color.BLACK);
        setPreferredSize(new Dimension(800, 450));
    }

    void showFrame(BufferedImage frame) {
        image.set(frame);
        repaint();
    }

    boolean hasFrame() {
        return image.get() != null;
    }

    void setCaption(String text) {
        caption = text;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        Graphics2D g = (Graphics2D) graphics;
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        BufferedImage frame = image.get();
        if (frame != null) {
            double scale = Math.min((double) getWidth() / frame.getWidth(),
                    (double) getHeight() / frame.getHeight());
            int width = (int) (frame.getWidth() * scale);
            int height = (int) (frame.getHeight() * scale);
            g.drawImage(frame, (getWidth() - width) / 2, (getHeight() - height) / 2, width, height, null);
        }

        String text = caption;
        if (text != null) {
            g.setFont(Theme.TITLE.deriveFont(18f));
            FontMetrics metrics = g.getFontMetrics();
            int textWidth = metrics.stringWidth(text);
            int x = (getWidth() - textWidth) / 2;
            int y = (getHeight() + metrics.getAscent() - metrics.getDescent()) / 2;
            g.setColor(new Color(0, 0, 0, 170));
            g.fillRoundRect(x - 16, y - metrics.getAscent() - 10, textWidth + 32, metrics.getHeight() + 20, 12, 12);
            g.setColor(Theme.TEXT);
            g.drawString(text, x, y);
        }
    }
}
