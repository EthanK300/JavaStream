package client;

import client.net.NetworkConfig;
import client.session.ClientRole;
import client.session.SessionState;
import common.cli.ArgParser;
import common.net.TcpConnection;
import common.net.UdpEndpoint;
import common.protocol.ControlCommand;
import common.protocol.ControlMessage;
import common.protocol.MediaPacket;
import common.protocol.Protocol;
import common.protocol.StreamCode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import client.media.ClipPlayback;
import client.media.VideoSender;
import client.media.VideoWindow;
import media.VideoPacket;
import media.AudioPacket;
import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Connects as STREAMER or VIEWER. Streamers can push TEXT lines and media
 * datagrams; viewers in PLAY receive {@code MSG} pushes on the control channel
 * and relayed media on their UDP socket. An {@code END} push from the server
 * means the room was closed and this client is done.
 */
public final class StreamClient implements AutoCloseable {

    private static final String EOF = "__EOF__";

    private final NetworkConfig config;
    private final AtomicReference<SessionState> state =
            new AtomicReference<>(SessionState.DISCONNECTED);
    private final BlockingQueue<String> replies = new LinkedBlockingQueue<>();
    private final AtomicBoolean readerRunning = new AtomicBoolean(false);
    private final AtomicBoolean ended = new AtomicBoolean(false);
    private final AtomicInteger mediaSequence = new AtomicInteger();

    private volatile TcpConnection control;
    private volatile UdpEndpoint media;
    private Thread readerThread;
    private Thread mediaThread;
    private String sessionId;
    private volatile ClientRole role;
    private volatile String streamCode;
    private volatile InetSocketAddress serverMedia;
    private volatile boolean mediaSetup;
    private VideoSender videoSender;
    private Thread videoThread;
    private volatile VideoWindow videoWindow;
    private volatile ClipPlayback clipPlayback;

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

    /** True once the server ended the session (room closed or connection lost). */
    public boolean isEnded() {
        return ended.get();
    }

    public void connect() throws IOException {
        if (state.get() != SessionState.DISCONNECTED) {
            throw new IllegalStateException("already connected: " + state.get());
        }

        media = config.mediaBindPort() == 0
                ? UdpEndpoint.bindEphemeral()
                : UdpEndpoint.bind("0.0.0.0", config.mediaBindPort());

        String hello;
        int serverMediaPort;
        try {
            control = TcpConnection.connect(
                    config.serverHost(),
                    config.controlPort(),
                    config.connectTimeoutMs());
            startReader();
            hello = awaitReply();
            sessionId = extractField(hello, "session=");
            String mediaPortField = extractField(hello, "mediaPort=");
            if (sessionId == null || mediaPortField == null) {
                throw new IOException("malformed HELLO: " + hello);
            }
            try {
                serverMediaPort = ArgParser.parseInt("mediaPort", mediaPortField, 1, 65535);
            } catch (IllegalArgumentException ex) {
                throw new IOException("malformed HELLO: " + hello);
            }
        } catch (IOException ex) {
            state.set(SessionState.CLOSED);
            closeSockets();
            throw ex;
        }
        serverMedia = new InetSocketAddress(
                control.remoteSocketAddress().getAddress(), serverMediaPort);
        startMediaReceiver();

        state.set(SessionState.CONNECTED);
        System.out.println("[client] " + hello);
        System.out.println("[client] media UDP " + media.localAddress());
    }

    /** @param code room code, or null/blank to generate one */
    public String stream(String code) throws IOException {
        requireState(SessionState.CONNECTED);
        String useCode = (code == null || code.isBlank()) ? StreamCode.generate() : requireCode(code);
        String reply = send(ControlCommand.STREAM, useCode);
        if (isOk(reply)) {
            role = ClientRole.STREAMER;
            streamCode = useCode;
            state.set(SessionState.JOINED);
        }
        return reply;
    }

    public String watch(String code) throws IOException {
        requireState(SessionState.CONNECTED);
        String useCode = requireCode(code);
        String reply = send(ControlCommand.WATCH, useCode);
        if (isOk(reply)) {
            role = ClientRole.VIEWER;
            streamCode = useCode;
            state.set(SessionState.JOINED);
            clipPlayback = new ClipPlayback(image -> {
                VideoWindow window = videoWindow;
                if (window != null) {
                    window.display(image);
                }
            });
        }
        return reply;
    }

    public String setup() throws IOException {
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        String reply = send(ControlCommand.SETUP, Integer.toString(media.localPort()));
        if (isOk(reply)) {
            mediaSetup = true;
            state.compareAndSet(SessionState.JOINED, SessionState.READY);
        }
        return reply;
    }

    public String play() throws IOException {
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        if (!mediaSetup) {
            String reply = setup();
            if (!isOk(reply)) {
                return reply;
            }
        }
        String reply = send(ControlCommand.PLAY, null);
        if (isOk(reply)) {
            if (clipPlayback != null) {
                clipPlayback.setPlaying(true);
            }
            state.set(SessionState.PLAYING);
        }
        return reply;
    }

    public String pause() throws IOException {
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        if (state.get() != SessionState.PLAYING) {
            state.set(SessionState.READY);
            System.out.println("[client] already paused");
            return "OK PAUSE state=READY";
        }
        String reply = send(ControlCommand.PAUSE, null);
        if (isOk(reply)) {
            state.set(SessionState.READY);
            if (clipPlayback != null) {
                clipPlayback.setPlaying(false);
            }
        }
        return reply;
    }

    /**
     * Streamer-only: publish a text line to playing viewers.
     */
    public String sendText(String text) throws IOException {
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        requireRole(ClientRole.STREAMER, "only streamers can send text");
        return send(ControlCommand.TEXT, requireMessage(text));
    }

    /**
     * Post to room chat as either role. Playback state does not mute chat.
     */
    public String sendChat(String text) throws IOException {
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        return send(ControlCommand.CHAT, requireMessage(text));
    }

    /**
     * Streamer-only: send one media datagram to the server for relay.
     * Requires SETUP (so the server knows our UDP source) and PLAY.
     */
    public void sendMedia(byte[] payload) throws IOException {
        requireState(SessionState.PLAYING);
        requireRole(ClientRole.STREAMER, "only streamers can send media");
        if (!mediaSetup) {
            throw new IllegalStateException("run setup before sending media");
        }
        MediaPacket packet = new MediaPacket(
                streamCode, mediaSequence.getAndIncrement(), System.currentTimeMillis(), payload);
        media.send(packet.encode(), serverMedia);
    }

    public void video(Path file) throws IOException {
        requireRole(ClientRole.STREAMER, "only streamers can start a video");
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        stopVideo();
        VideoSender sender = new VideoSender(file);
        try {
            if (!isOk(play())) {
                sender.close();
                return;
            }
        } catch (IOException | RuntimeException ex) {
            sender.close();
            throw ex;
        }
        videoSender = sender;
        UdpEndpoint socket = media;
        videoThread = new Thread(() -> sender.stream(socket, serverMedia,
                UUID.randomUUID(), streamCode, mediaSequence::getAndIncrement,
                () -> state.get() == SessionState.PLAYING), "video-sender");
        videoThread.setDaemon(true);
        videoThread.start();
        System.out.println("[video] streaming " + file);
    }

    public void openVideoWindow() throws Exception {
        if (role == ClientRole.VIEWER && videoWindow == null) {
            videoWindow = new VideoWindow();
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

    public String teardown() throws IOException {
        TcpConnection conn = control;
        if (conn == null || !conn.isOpen() || ended.get()) {
            state.set(SessionState.CLOSED);
            closeSockets();
            return null;
        }
        String reply;
        try {
            reply = send(ControlCommand.TEARDOWN, null);
        } finally {
            state.set(SessionState.CLOSED);
            closeSockets();
        }
        return reply;
    }

    private static String requireCode(String raw) {
        return StreamCode.parse(raw).orElseThrow(() ->
                new IllegalArgumentException("invalid stream code (" + StreamCode.describeRule() + ")"));
    }

    private static String requireMessage(String text) {
        if (!Protocol.isValidMessage(text)) {
            throw new IllegalArgumentException("message must be 1-" + Protocol.MAX_MESSAGE_LENGTH
                    + " printable characters");
        }
        return text;
    }

    private void requireRole(ClientRole required, String error) {
        if (role != required) {
            throw new IllegalStateException(error);
        }
    }

    private static boolean isOk(String reply) {
        return reply != null && reply.startsWith("OK ");
    }

    private void startReader() {
        readerRunning.set(true);
        readerThread = new Thread(this::readLoop, "control-reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    private void startMediaReceiver() {
        mediaThread = new Thread(this::mediaLoop, "media-receiver");
        mediaThread.setDaemon(true);
        mediaThread.start();
    }

    private void readLoop() {
        try {
            while (readerRunning.get()) {
                TcpConnection conn = control;
                if (conn == null || !conn.isOpen()) {
                    break;
                }
                String line = conn.readLine();
                if (line == null) {
                    break;
                }
                if (Protocol.isPush(line, Protocol.PUSH_MSG)) {
                    handleIncomingMsg(line);
                } else if (Protocol.isPush(line, Protocol.PUSH_CHAT)) {
                    handleIncomingChat(line);
                } else if (Protocol.isPush(line, Protocol.PUSH_END)) {
                    handleEnd(line);
                } else {
                    replies.offer(line);
                }
            }
        } catch (IOException ex) {
            // fall through to EOF handling
        }
        if (readerRunning.get() && state.get() != SessionState.CLOSED) {
            ended.set(true);
        }
        replies.offer(EOF);
    }

    private void handleEnd(String line) {
        String reason = extractField(line, "reason=");
        System.out.println("[client] stream " + extractField(line, "code=") + " ended"
                + (reason != null ? " (" + reason + ")" : ""));
        ended.set(true);
        state.set(SessionState.CLOSED);
    }

    /**
     * Stream feed: only show while this viewer is PLAYING.
     */
    private void handleIncomingMsg(String line) {
        if (role != ClientRole.VIEWER || state.get() != SessionState.PLAYING) {
            return;
        }
        // MSG <timestamp> <text...>
        String rest = line.substring(Protocol.PUSH_MSG.length()).trim();
        int space = rest.indexOf(' ');
        if (space < 0) {
            System.out.println("[stream] " + rest);
            return;
        }
        System.out.println("[stream] " + rest.substring(0, space) + "  " + rest.substring(space + 1));
    }

    /**
     * Room chat: show for streamers and viewers, including while paused.
     * Format: CHATMSG <timestamp> <fromId> <text...>
     */
    private void handleIncomingChat(String line) {
        String[] parts = line.substring(Protocol.PUSH_CHAT.length()).trim().split(" ", 3);
        if (parts.length < 3) {
            System.out.println("[chat] " + String.join(" ", parts));
            return;
        }
        System.out.println("[chat] " + parts[0] + "  " + parts[1] + ": " + parts[2]);
    }

    /**
     * Viewer media feed. Only datagrams from the server's media address that
     * carry this client's room code are accepted.
     */
    private void mediaLoop() {
        byte[] buffer = new byte[MediaPacket.MAX_DATAGRAM];
        while (true) {
            UdpEndpoint endpoint = media;
            if (endpoint == null || endpoint.isClosed()) {
                return;
            }
            DatagramPacket datagram;
            try {
                datagram = endpoint.receive(buffer);
            } catch (IOException ex) {
                return;
            }
            if (!datagram.getSocketAddress().equals(serverMedia)
                    || role != ClientRole.VIEWER
                    || state.get() != SessionState.PLAYING) {
                continue;
            }
            Optional<MediaPacket> packet = MediaPacket.decode(
                    datagram.getData(), datagram.getOffset(), datagram.getLength());
            if (packet.isEmpty() || !packet.get().code().equals(streamCode)) {
                continue;
            }
            onMedia(packet.get());
        }
    }

    private void onMedia(MediaPacket packet) {
        byte[] payload = packet.payload();
        AudioPacket audio = AudioPacket.decode(payload);
        ClipPlayback playback = clipPlayback;
        if (audio != null) {
            if (playback != null) {
                playback.accept(audio);
            }
            return;
        }
        VideoPacket video = VideoPacket.decode(new DatagramPacket(payload, payload.length));
        if (video != null) {
            if (playback != null) {
                playback.accept(video);
            }
            return;
        }
        String preview = new String(packet.payload(), StandardCharsets.UTF_8)
                .replaceAll("\\p{Cntrl}", "?");
        if (preview.length() > 80) {
            preview = preview.substring(0, 80) + "...";
        }
        System.out.println("[media] seq=" + packet.sequence()
                + " bytes=" + packet.payload().length + "  " + preview);
    }

    private String send(ControlCommand command, String argument) throws IOException {
        String line = new ControlMessage(command, argument).toWire();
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
            if (EOF.equals(reply)) {
                replies.offer(EOF);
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
        if (clipPlayback != null) {
            clipPlayback.close();
        }
        if (videoWindow != null) {
            videoWindow.close();
        }
        readerRunning.set(false);
        TcpConnection conn = control;
        control = null;
        if (conn != null) {
            try {
                conn.close();
            } catch (IOException ignored) {
                // closing
            }
        }
        UdpEndpoint endpoint = media;
        media = null;
        if (endpoint != null) {
            endpoint.close();
        }
    }

    @Override
    public void close() {
        if (state.get() != SessionState.CLOSED && !ended.get() && control != null) {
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
