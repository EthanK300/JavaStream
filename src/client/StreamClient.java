package client;

import client.net.NetworkConfig;
import client.net.TcpConnection;
import client.net.UdpEndpoint;
import client.protocol.ControlCommand;
import client.session.ClientRole;
import client.session.SessionState;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.net.DatagramPacket;
import java.nio.file.Path;
import java.util.UUID;
import javax.imageio.ImageIO;
import client.media.FrameAssembler;
import client.media.VideoSender;
import client.media.VideoWindow;
import media.VideoPacket;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Connects as STREAMER or VIEWER. Streamers can push TEXT lines; viewers in
 * PLAY receive {@code MSG <timestamp> <text>} pushes on the control channel.
 */
public final class StreamClient implements AutoCloseable {

    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int DEFAULT_CODE_LEN = 6;

    private final NetworkConfig config;
    private final AtomicReference<SessionState> state =
            new AtomicReference<>(SessionState.DISCONNECTED);
    private final BlockingQueue<String> replies = new LinkedBlockingQueue<>();
    private final AtomicBoolean readerRunning = new AtomicBoolean(false);

    private TcpConnection control;
    private UdpEndpoint media;
    private Thread readerThread;
    private String sessionId;
    private ClientRole role;
    private String streamCode;
    private InetSocketAddress mediaServer;
    private VideoSender videoSender;
    private Thread videoThread;
    private VideoWindow videoWindow;
    private boolean mediaSetup;

    public StreamClient(NetworkConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public SessionState state() {
        return state.get();
    }

    public String sessionId() {
        return sessionId;
    }

    public ClientRole role() {
        return role;
    }

    public String streamCode() {
        return streamCode;
    }

    public int localMediaPort() {
        return media != null ? media.localPort() : -1;
    }

    public void connect() throws IOException {
        if (state.get() != SessionState.DISCONNECTED) {
            throw new IllegalStateException("already connected: " + state.get());
        }

        media = config.mediaBindPort() == 0
                ? UdpEndpoint.bindEphemeral()
                : UdpEndpoint.bind("0.0.0.0", config.mediaBindPort());

        control = TcpConnection.connect(
                config.serverHost(),
                config.controlPort(),
                config.connectTimeoutMs());

        startReader();

        String hello = awaitReply();
        if (hello == null) {
            close();
            throw new IOException("server closed before HELLO");
        }
        sessionId = extractField(hello, "session=");
        String port = extractField(hello, "mediaPort=");
        if (port != null) {
            mediaServer = new InetSocketAddress(control.remoteSocketAddress().getAddress(),
                    Integer.parseInt(port));
        }
        state.set(SessionState.CONNECTED);
        System.out.println("[client] " + hello);
        System.out.println("[client] media UDP " + media.localAddress());
    }

    public String stream(String code) throws IOException {
        requireState(SessionState.CONNECTED);
        String useCode = (code == null || code.isBlank()) ? generateCode() : normalizeCode(code);
        String reply = send(ControlCommand.STREAM.name() + " " + useCode);
        if (reply != null && reply.startsWith("OK ")) {
            role = ClientRole.STREAMER;
            streamCode = extractField(reply, "code=");
            if (streamCode == null) {
                streamCode = useCode;
            }
            state.set(SessionState.JOINED);
        }
        return reply;
    }

    public String watch(String code) throws IOException {
        requireState(SessionState.CONNECTED);
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("watch requires a stream code");
        }
        String useCode = normalizeCode(code);
        String reply = send(ControlCommand.WATCH.name() + " " + useCode);
        if (reply != null && reply.startsWith("OK ")) {
            role = ClientRole.VIEWER;
            streamCode = extractField(reply, "code=");
            if (streamCode == null) {
                streamCode = useCode;
            }
            state.set(SessionState.JOINED);
        }
        return reply;
    }

    public String setup() throws IOException {
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        String reply = send(ControlCommand.SETUP.name() + " " + media.localPort());
        if (reply != null && reply.startsWith("OK ")) {
            mediaSetup = true;
        }
        if (reply != null && reply.startsWith("OK ") && state.get() == SessionState.JOINED) {
            state.set(SessionState.READY);
        }
        return reply;
    }

    public String play() throws IOException {
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        if (!mediaSetup) {
            String setupReply = setup();
            if (!setupReply.startsWith("OK ")) {
                return setupReply;
            }
        }
        String reply = send(ControlCommand.PLAY.name());
        if (reply != null && reply.startsWith("OK ")) {
            state.set(SessionState.PLAYING);
        }
        return reply;
    }

    /** Start a clip on the existing UDP socket while the CLI continues handling chat. */
    public void video(Path file) throws IOException {
        if (role != ClientRole.STREAMER) {
            throw new IllegalStateException("only streamers can start a video");
        }
        if (mediaServer == null) {
            throw new IOException("server did not advertise a media port");
        }
        stopVideo();
        VideoSender sender = new VideoSender(file);
        try {
            String reply = play();
            if (!reply.startsWith("OK ")) {
                sender.close();
                return;
            }
        } catch (IOException | RuntimeException ex) {
            sender.close();
            throw ex;
        }
        videoSender = sender;
        UdpEndpoint socket = media;
        Thread thread = new Thread(() -> sender.stream(socket, mediaServer,
                UUID.fromString(sessionId), () -> state.get() == SessionState.PLAYING),
                "video-sender");
        thread.setDaemon(true);
        videoThread = thread;
        thread.start();
        System.out.println("[video] streaming " + file);
    }

    public void openVideoWindow() throws Exception {
        if (role != ClientRole.VIEWER || videoWindow != null) {
            return;
        }
        videoWindow = new VideoWindow();
        VideoWindow window = videoWindow;
        UdpEndpoint socket = media;
        Thread thread = new Thread(() -> receiveVideo(socket, window), "video-receiver");
        thread.setDaemon(true);
        thread.start();
    }

    private void receiveVideo(UdpEndpoint socket, VideoWindow window) {
        FrameAssembler assembler = new FrameAssembler();
        byte[] buffer = new byte[VideoPacket.MAX_PACKET + 1];
        try {
            while (!socket.isClosed()) {
                DatagramPacket datagram = socket.receive(buffer);
                if (!datagram.getSocketAddress().equals(mediaServer)
                        || state.get() != SessionState.PLAYING) {
                    continue;
                }
                VideoPacket packet = VideoPacket.decode(datagram);
                if (packet == null) {
                    continue;
                }
                byte[] jpeg = assembler.accept(packet);
                if (jpeg != null) {
                    var image = ImageIO.read(new ByteArrayInputStream(jpeg));
                    if (image != null) {
                        window.display(image);
                    }
                }
            }
        } catch (IOException ex) {
            if (!socket.isClosed()) {
                System.err.println("[video] receive failed: " + ex.getMessage());
            }
        }
    }

    public String pause() throws IOException {
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        if (state.get() != SessionState.PLAYING) {
            // Already muted / never started — treat as paused.
            state.set(SessionState.READY);
            System.out.println("[client] already paused");
            return "OK PAUSE state=READY";
        }
        String reply = send(ControlCommand.PAUSE.name());
        if (reply != null && reply.startsWith("OK ")) {
            state.set(SessionState.READY);
        }
        return reply;
    }

    /**
     * Streamer-only: publish a text line to playing viewers.
     */
    public String sendText(String text) throws IOException {
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        if (role != ClientRole.STREAMER) {
            throw new IllegalStateException("only streamers can send text");
        }
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("text required");
        }
        return send(ControlCommand.TEXT.name() + " " + text);
    }

    /**
     * Viewer-only: post to the room chat (delivered even to paused viewers).
     */
    public String sendChat(String text) throws IOException {
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        if (role != ClientRole.VIEWER) {
            throw new IllegalStateException("only viewers can chat");
        }
        if (text == null || text.isEmpty()) {
            throw new IllegalArgumentException("text required");
        }
        return send(ControlCommand.CHAT.name() + " " + text);
    }

    public String teardown() throws IOException {
        if (control == null || !control.isOpen()) {
            state.set(SessionState.CLOSED);
            stopReader();
            return null;
        }
        String reply = send(ControlCommand.TEARDOWN.name());
        state.set(SessionState.CLOSED);
        closeSockets();
        return reply;
    }

    public static String generateCode() {
        SecureRandom random = new SecureRandom();
        StringBuilder sb = new StringBuilder(DEFAULT_CODE_LEN);
        for (int i = 0; i < DEFAULT_CODE_LEN; i++) {
            sb.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
        }
        return sb.toString();
    }

    public static String normalizeCode(String raw) {
        return raw.trim().toUpperCase(Locale.ROOT);
    }

    private void startReader() {
        readerRunning.set(true);
        readerThread = new Thread(this::readLoop, "control-reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    private void stopReader() {
        readerRunning.set(false);
        if (readerThread != null) {
            readerThread.interrupt();
            readerThread = null;
        }
    }

    private void readLoop() {
        try {
            while (readerRunning.get() && control != null && control.isOpen()) {
                String line = control.readLine();
                if (line == null) {
                    replies.offer("__EOF__");
                    break;
                }
                if (line.startsWith("MSG ")) {
                    handleIncomingMsg(line);
                } else if (line.startsWith("CHATMSG ")) {
                    handleIncomingChat(line);
                } else {
                    replies.offer(line);
                }
            }
        } catch (IOException ex) {
            if (readerRunning.get()) {
                replies.offer("__EOF__");
            }
        }
    }

    /**
     * Stream feed: only show while this viewer is PLAYING.
     */
    private void handleIncomingMsg(String line) {
        if (role != ClientRole.VIEWER) {
            return;
        }
        if (state.get() != SessionState.PLAYING) {
            return;
        }
        // MSG <timestamp> <text...>
        String rest = line.substring(4).trim();
        int space = rest.indexOf(' ');
        if (space < 0) {
            System.out.println("[stream] " + rest);
            return;
        }
        String timestamp = rest.substring(0, space);
        String text = rest.substring(space + 1);
        System.out.println("[stream] " + timestamp + "  " + text);
    }

    /**
     * Room chat: always show for viewers (pause does not mute chat).
     * Format: CHATMSG <timestamp> <fromId> <text...>
     */
    private void handleIncomingChat(String line) {
        if (role != ClientRole.VIEWER) {
            return;
        }
        String rest = line.substring("CHATMSG ".length()).trim();
        int first = rest.indexOf(' ');
        if (first < 0) {
            System.out.println("[chat] " + rest);
            return;
        }
        String timestamp = rest.substring(0, first);
        String afterTs = rest.substring(first + 1).trim();
        int second = afterTs.indexOf(' ');
        if (second < 0) {
            System.out.println("[chat] " + timestamp + "  " + afterTs);
            return;
        }
        String fromId = afterTs.substring(0, second);
        String text = afterTs.substring(second + 1);
        System.out.println("[chat] " + timestamp + "  " + fromId + ": " + text);
    }

    private String send(String line) throws IOException {
        System.out.println("[client] >> " + line);
        control.writeLine(line);
        String reply = awaitReply();
        System.out.println("[client] << " + reply);
        return reply;
    }

    private String awaitReply() throws IOException {
        try {
            String reply = replies.poll(30, TimeUnit.SECONDS);
            if (reply == null) {
                throw new IOException("timed out waiting for server reply");
            }
            if ("__EOF__".equals(reply)) {
                throw new IOException("connection closed");
            }
            return reply;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted waiting for reply", ex);
        }
    }

    private void requireState(SessionState... allowed) {
        SessionState current = state.get();
        for (SessionState ok : allowed) {
            if (current == ok) {
                return;
            }
        }
        throw new IllegalStateException("invalid state " + current);
    }

    private static String extractField(String line, String key) {
        int idx = line.indexOf(key);
        if (idx < 0) {
            return null;
        }
        int start = idx + key.length();
        int end = line.indexOf(' ', start);
        return end < 0 ? line.substring(start) : line.substring(start, end);
    }

    private void closeSockets() {
        stopVideo();
        if (videoWindow != null) {
            videoWindow.close();
        }
        stopReader();
        if (control != null) {
            try {
                control.close();
            } catch (IOException ignored) {
                // closing
            }
            control = null;
        }
        if (media != null) {
            media.close();
            media = null;
        }
    }

    private void stopVideo() {
        if (videoSender != null) {
            videoSender.close();
        }
        if (videoThread != null) {
            videoThread.interrupt();
            try {
                videoThread.join(2000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void close() {
        if (state.get() != SessionState.CLOSED && control != null && control.isOpen()) {
            try {
                teardown();
                return;
            } catch (IOException ignored) {
                // fall through to force-close
            }
        }
        state.set(SessionState.CLOSED);
        closeSockets();
    }
}
