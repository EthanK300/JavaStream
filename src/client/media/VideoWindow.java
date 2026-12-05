package client.media;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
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

    /**
     * @param onClose run (on the Swing thread) when the user closes the window;
     *                the window itself stays open until {@link #close()}
     */
    public VideoWindow(Runnable onClose) throws Exception {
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
            window.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            window.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent event) {
                    onClose.run();
                }
            });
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
