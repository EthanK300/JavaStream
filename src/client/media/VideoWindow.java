package client.media;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

/** repaint() coalesces updates so a slow UI does not queue every video frame. */
public final class VideoWindow {
    private final AtomicReference<BufferedImage> image = new AtomicReference<>();
    private JFrame window;
    private JPanel panel;

    public VideoWindow() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            window = new JFrame("JavaStream video");
            panel = new JPanel() {
                @Override
                protected void paintComponent(Graphics graphics) {
                    super.paintComponent(graphics);
                    BufferedImage frame = image.get();
                    if (frame != null) {
                        double scale = Math.min((double) getWidth() / frame.getWidth(),
                                (double) getHeight() / frame.getHeight());
                        int width = (int) (frame.getWidth() * scale);
                        int height = (int) (frame.getHeight() * scale);
                        graphics.drawImage(frame, (getWidth() - width) / 2,
                                (getHeight() - height) / 2, width, height, null);
                    }
                }
            };
            panel.setPreferredSize(new Dimension(640, 360));
            window.add(panel, BorderLayout.CENTER);
            window.setDefaultCloseOperation(JFrame.HIDE_ON_CLOSE);
            window.pack();
            window.setVisible(true);
        });
    }

    public void display(BufferedImage frame) {
        image.set(frame);
        panel.repaint();
    }

    public void close() {
        SwingUtilities.invokeLater(window::dispose);
    }
}
