package client.ui;

import client.UserAction;
import client.UserAction.Kind;
import client.session.ClientRole;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.time.Instant;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSlider;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * Twitch-style client window: video top-left, stream details and controls
 * under it, chat on the right.
 *
 * <p>The window never talks to the network. User input becomes
 * {@link UserAction}s handed to {@code actions}; results come back through the
 * public methods here, which are safe to call from any thread.
 */
public final class StreamWindow {

    private final ClientRole role;
    private final Consumer<UserAction> actions;
    private final boolean desktopCaptureSupported = System.getProperty("os.name").startsWith("Windows");

    private final JFrame frame;
    private final VideoPanel video = new VideoPanel();
    private final ChatPanel chat;
    private final JLabel status = Theme.label("", Theme.BOLD, Theme.MUTED);
    private final JLabel videoInfo = Theme.label(" ", Theme.BODY, Theme.MUTED);
    private final JLabel announcement = Theme.label(" ", Theme.BODY.deriveFont(Font.ITALIC), Theme.TEXT);
    private final JButton playPause = Theme.button("Play", true);
    private final JButton leave;
    private final JButton mute;
    private final JLabel volumeLabel = Theme.label("100%", Theme.BODY, Theme.MUTED);
    private JSlider volumeSlider;
    private JButton chooseVideo;
    private JButton shareScreen;
    private JButton stopSharing;
    private JButton sendText;
    private JTextField textField;

    // Swing-thread state
    private boolean muted;
    private boolean syncingAudio;
    private boolean playing;
    private boolean ended;
    private String endMessage;

    private StreamWindow(ClientRole role, String code, String chatId, Consumer<UserAction> actions) {
        this.role = role;
        this.actions = actions;
        boolean streamer = role == ClientRole.STREAMER;

        frame = new JFrame("JavaStream — " + code + (streamer ? " (streaming)" : " (watching)"));
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                requestQuit();
            }
        });

        chat = new ChatPanel(chatId, text -> actions.accept(UserAction.of(Kind.CHAT, text)));
        leave = Theme.button(streamer ? "End stream" : "Leave", false);
        mute = Theme.button(muteText(), false);

        JPanel main = new JPanel(new BorderLayout());
        main.setBackground(Theme.BACKGROUND);
        main.add(video, BorderLayout.CENTER);
        main.add(buildDetails(code, chatId), BorderLayout.SOUTH);

        JPanel root = new JPanel(new BorderLayout());
        root.add(main, BorderLayout.CENTER);
        root.add(chat, BorderLayout.EAST);
        frame.setContentPane(root);
        frame.setMinimumSize(new Dimension(900, 560));
        frame.setSize(1200, 760);
        frame.setLocationRelativeTo(null);

        chat.appendSystem(streamer
                ? "Welcome! Share the code " + code + " so viewers can join."
                : "Welcome to the " + code + " chat!");
        refresh();
        frame.setVisible(true);
    }

    /** Builds and shows the window on the Swing thread. */
    public static StreamWindow open(ClientRole role, String code, String chatId,
            Consumer<UserAction> actions) throws Exception {
        StreamWindow[] holder = new StreamWindow[1];
        SwingUtilities.invokeAndWait(() -> holder[0] = new StreamWindow(role, code, chatId, actions));
        return holder[0];
    }

    private JPanel buildDetails(String code, String chatId) {
        boolean streamer = role == ClientRole.STREAMER;
        JPanel details = new JPanel();
        details.setLayout(new BoxLayout(details, BoxLayout.Y_AXIS));
        details.setBackground(Theme.SURFACE);
        details.setBorder(BorderFactory.createEmptyBorder(14, 18, 14, 18));

        JPanel title = row();
        title.add(Theme.label(code, Theme.TITLE, Theme.TEXT));
        title.add(Theme.badge(streamer ? "STREAMER" : "VIEWER", Theme.ACCENT));
        title.add(status);
        details.add(title);

        details.add(Box.createVerticalStrut(4));
        details.add(leftAligned(Theme.label(streamer
                ? "Viewers join with the code " + code + ".  Your chat name is " + chatId + "."
                : "Your chat name is " + chatId + ".", Theme.BODY, Theme.MUTED)));
        if (streamer) {
            details.add(leftAligned(videoInfo));
        }
        details.add(leftAligned(announcement));
        details.add(Box.createVerticalStrut(10));

        JPanel controls = row();
        playPause.addActionListener(e ->
                actions.accept(UserAction.of(playing ? Kind.PAUSE : Kind.PLAY)));
        controls.add(playPause);
        if (streamer) {
            chooseVideo = Theme.button("Stream video…", false);
            chooseVideo.addActionListener(e -> chooseVideoFile());
            controls.add(chooseVideo);
        }
        leave.addActionListener(e -> requestQuit());
        controls.add(leave);
        controls.add(Box.createHorizontalStrut(16));
        mute.setToolTipText(streamer ? "Send silence instead of the clip's audio" : "Silence playback");
        mute.addActionListener(e -> actions.accept(UserAction.of(Kind.MUTE, muted ? "off" : "on")));
        controls.add(mute);
        if (!streamer) {
            volumeSlider = new JSlider(0, 100, 100);
            volumeSlider.setOpaque(false);
            volumeSlider.setFocusable(false);
            volumeSlider.setPreferredSize(new Dimension(120, volumeSlider.getPreferredSize().height));
            volumeSlider.setToolTipText("Volume");
            volumeSlider.addChangeListener(e -> {
                volumeLabel.setText(volumeSlider.getValue() + "%");
                if (syncingAudio) {
                    return;
                }
                if (muted) {
                    actions.accept(UserAction.of(Kind.MUTE, "off"));
                }
                actions.accept(UserAction.of(Kind.VOLUME, Integer.toString(volumeSlider.getValue())));
            });
            controls.add(Theme.label("Volume", Theme.BODY, Theme.MUTED));
            controls.add(volumeSlider);
            controls.add(volumeLabel);
        }
        details.add(controls);

        if (streamer) {
            details.add(Box.createVerticalStrut(8));
            JPanel screenRow = row();
            shareScreen = Theme.button("Share screen + sound", false);
            shareScreen.setEnabled(desktopCaptureSupported);
            shareScreen.setToolTipText(desktopCaptureSupported
                    ? "Share the desktop and sound from the default speaker/headphone output"
                    : "Live desktop capture requires a Windows streamer");
            shareScreen.addActionListener(e -> actions.accept(UserAction.of(Kind.SCREEN)));
            stopSharing = Theme.button("Stop sharing", false);
            stopSharing.setEnabled(false);
            stopSharing.addActionListener(e -> actions.accept(UserAction.of(Kind.STOP_SCREEN)));
            screenRow.add(shareScreen);
            screenRow.add(stopSharing);
            screenRow.add(Theme.label("Windows desktop and default output audio", Theme.BODY, Theme.MUTED));
            details.add(screenRow);
            details.add(Box.createVerticalStrut(8));
            JPanel textRow = row();
            textField = Theme.field(36);
            sendText = Theme.button("Send to viewers", false);
            Runnable submit = () -> {
                String text = textField.getText().trim();
                if (!text.isEmpty()) {
                    actions.accept(UserAction.of(Kind.TEXT, text));
                    textField.setText("");
                }
            };
            textField.addActionListener(e -> submit.run());
            sendText.addActionListener(e -> submit.run());
            textField.setToolTipText("Stream text, shown to viewers who are playing");
            textRow.add(textField);
            textRow.add(sendText);
            details.add(textRow);
        }
        return details;
    }

    private static JPanel row() {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        return row;
    }

    private static JComponent leftAligned(JLabel label) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.add(label);
        return row;
    }

    private void chooseVideoFile() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Choose a video to stream");
        chooser.setFileFilter(new FileNameExtensionFilter(
                "Video files", "mp4", "mkv", "mov", "avi", "webm", "m4v", "flv", "wmv"));
        if (chooser.showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) {
            File file = chooser.getSelectedFile();
            actions.accept(UserAction.of(Kind.VIDEO, file.getAbsolutePath()));
        }
    }

    private void requestQuit() {
        if (role == ClientRole.STREAMER && !ended) {
            int choice = JOptionPane.showConfirmDialog(frame,
                    "End the stream? All viewers will be disconnected.",
                    "End stream", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
            if (choice != JOptionPane.OK_OPTION) {
                return;
            }
        }
        actions.accept(UserAction.of(Kind.QUIT));
    }

    /** Recomputes status, buttons and the video caption from the current state. */
    private void refresh() {
        if (ended) {
            status.setText("OFFLINE");
            status.setForeground(Theme.MUTED);
        } else if (playing) {
            status.setText("● LIVE");
            status.setForeground(Theme.LIVE);
        } else {
            status.setText("PAUSED");
            status.setForeground(Theme.MUTED);
        }
        playPause.setText(playing ? "Pause" : "Play");
        video.setCaption(caption());
    }

    private String muteText() {
        String target = role == ClientRole.STREAMER ? " audio" : "";
        return (muted ? "Unmute" : "Mute") + target;
    }

    private String caption() {
        if (ended) {
            return "Stream ended: " + endMessage;
        }
        boolean streamer = role == ClientRole.STREAMER;
        if (!video.hasFrame()) {
            if (streamer) {
                return playing ? "Starting stream…" : "Choose a video file or share your screen";
            }
            return playing ? "Waiting for the streamer's video…" : "Press Play to start watching";
        }
        return playing ? null : "Paused";
    }

    // ---- thread-safe API used by the client ----

    public void showFrame(BufferedImage image) {
        boolean first = !video.hasFrame();
        video.showFrame(image);
        if (first) {
            SwingUtilities.invokeLater(this::refresh);
        }
    }

    public void setPlaying(boolean nowPlaying) {
        SwingUtilities.invokeLater(() -> {
            playing = nowPlaying;
            refresh();
        });
    }

    public void addChat(Instant time, String fromId, boolean fromStreamer, String text) {
        SwingUtilities.invokeLater(() -> chat.appendChat(time, fromId, fromStreamer, text));
    }

    public void addSystemMessage(String text) {
        SwingUtilities.invokeLater(() -> chat.appendSystem(text));
    }

    public void showStreamText(String text) {
        SwingUtilities.invokeLater(() -> {
            announcement.setText("Announcement: " + text);
            chat.appendAnnouncement(text);
        });
    }

    /** Reflects the client's audio settings; {@code volume} is 0.0-1.0. */
    public void setAudio(boolean nowMuted, double volume) {
        SwingUtilities.invokeLater(() -> {
            muted = nowMuted;
            mute.setText(muteText());
            mute.setForeground(muted ? Theme.LIVE.brighter() : Theme.TEXT);
            if (volumeSlider != null) {
                syncingAudio = true;
                volumeSlider.setValue((int) Math.round(volume * 100));
                syncingAudio = false;
            }
        });
    }

    public void setVideoStatus(String text) {
        SwingUtilities.invokeLater(() -> videoInfo.setText("Video: " + text));
    }

    public void setScreenSharing(boolean active) {
        SwingUtilities.invokeLater(() -> {
            if (shareScreen != null) {
                shareScreen.setEnabled(desktopCaptureSupported && !ended && !active);
                stopSharing.setEnabled(!ended && active);
            }
        });
    }

    /** The session is over; the window stays open read-only until the user closes it. */
    public void showEnded(String message) {
        SwingUtilities.invokeLater(() -> {
            ended = true;
            endMessage = message;
            playing = false;
            playPause.setEnabled(false);
            playPause.setBackground(Theme.INPUT);
            mute.setEnabled(false);
            if (volumeSlider != null) {
                volumeSlider.setEnabled(false);
            }
            if (chooseVideo != null) {
                chooseVideo.setEnabled(false);
                shareScreen.setEnabled(false);
                stopSharing.setEnabled(false);
                sendText.setEnabled(false);
                textField.setEnabled(false);
            }
            leave.setText("Close");
            chat.setInputEnabled(false);
            chat.appendSystem("Stream ended: " + message + ". Close the window to exit.");
            refresh();
        });
    }

    public void dispose() {
        SwingUtilities.invokeLater(frame::dispose);
    }
}
