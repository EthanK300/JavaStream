package client;

import client.media.ClipPlayback;
import client.media.VideoSender;
import client.net.NetworkConfig;
import client.session.ClientRole;
import client.session.SessionState;
import common.cli.ArgParser;
import common.net.TcpConnection;
import common.net.UdpEndpoint;
import common.protocol.ControlCommand;
import common.protocol.ControlMessage;
import common.protocol.MediaPacket;
import common.protocol.AudioPacket;
import common.protocol.Protocol;
import common.protocol.StreamCode;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;

/**
 * Connects as STREAMER or VIEWER. Streamers push TEXT lines and video clips;
 * viewers in PLAY receive {@code MSG} pushes on the control channel and
 * relayed video on their UDP socket. An {@code END} push from the server
 * means the room or server closed and this client is done.
 */
public final class StreamClient implements AutoCloseable {

    private static final String EOF = "__EOF__";

    private final NetworkConfig config;
    private final int videoFps;
    private final AtomicReference<SessionState> state =
            new AtomicReference<>(SessionState.DISCONNECTED);
    private final BlockingQueue<String> replies = new LinkedBlockingQueue<>();
    private final AtomicBoolean readerRunning = new AtomicBoolean(false);
    private final AtomicBoolean ended = new AtomicBoolean(false);
    private volatile boolean tearingDown;
    private final AtomicInteger frameIds = new AtomicInteger();

    private volatile TcpConnection control;
    private volatile UdpEndpoint media;
    private Thread readerThread;
    private Thread mediaThread;
    private String sessionId;
    private volatile ClientRole role;
    private volatile String streamCode;
    private volatile InetSocketAddress serverMedia;
    private volatile boolean mediaSetup;
    private volatile VideoSender videoSender;
    private volatile boolean screenSharing;
    private volatile boolean screenPaused;
    private Thread videoThread;
    private volatile ClipPlayback clipPlayback;
    private volatile ClientListener listener = new ClientListener() {};
    private volatile boolean audioMuted;
    private volatile double volume = 1.0;

    public StreamClient(NetworkConfig config) {
        this(config, VideoSender.DEFAULT_FPS);
    }

    public StreamClient(NetworkConfig config, int videoFps) {
        if (videoFps != 15 && videoFps != 30) {
            throw new IllegalArgumentException("fps must be 15 or 30");
        }
        this.config = Objects.requireNonNull(config, "config");
        this.videoFps = videoFps;
    }

    public void setListener(ClientListener listener) {
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    /** This client's name in room chat. */
    public String chatId() {
        return sessionId == null ? null : Protocol.chatId(sessionId);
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
            clipPlayback = new ClipPlayback(image -> listener.onVideoFrame(image));
            applyGain();
        }
        return reply;
    }

    /**
     * Viewers: silence local playback. Streamers: send silence to viewers
     * (the audio timeline keeps running so pictures stay in sync).
     */
    public void setAudioMuted(boolean muted) {
        audioMuted = muted;
        applyGain();
    }

    public boolean isAudioMuted() {
        return audioMuted;
    }

    /** Viewer playback volume, 0.0 (silent) to 1.0 (as sent). */
    public void setVolume(double volume) {
        this.volume = Math.max(0.0, Math.min(1.0, volume));
        applyGain();
    }

    public double volume() {
        return volume;
    }

    private void applyGain() {
        ClipPlayback playback = clipPlayback;
        if (playback != null) {
            playback.setGain(audioMuted ? 0.0 : volume);
        }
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
        if (screenSharing && screenPaused) {
            return startScreenSharing();
        }
        return playControl();
    }

    private String playControl() throws IOException {
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        if (clipPlayback != null) {
            clipPlayback.prepareAudio();
        }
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
            if (screenSharing) {
                stopVideo();
                screenPaused = true;
                videoStatus("screen sharing paused; Play resumes the current desktop");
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

    public void video(Path file) throws IOException {
        requireRole(ClientRole.STREAMER, "only streamers can start a video");
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        VideoSender sender = new VideoSender(file, videoFps);
        startSender(sender, false, "streaming " + file.getFileName());
    }

    public void shareScreen() throws IOException {
        startScreenSharing();
    }

    private String startScreenSharing() throws IOException {
        requireRole(ClientRole.STREAMER, "only streamers can share a screen");
        requireState(SessionState.JOINED, SessionState.READY, SessionState.PLAYING);
        VideoSender sender = VideoSender.screen(videoFps);
        return startSender(sender, true, "sharing desktop and computer sound");
    }

    private String startSender(VideoSender sender, boolean screen, String status) throws IOException {
        stopVideo();
        screenSharing = false;
        screenPaused = false;
        listener.onScreenSharing(false);
        String reply;
        try {
            reply = playControl();
            if (!isOk(reply)) {
                sender.close();
                return reply;
            }
        } catch (IOException | RuntimeException ex) {
            sender.close();
            throw ex;
        }
        videoSender = sender;
        screenSharing = screen;
        screenPaused = false;
        listener.onScreenSharing(screen);
        UdpEndpoint socket = media;
        videoThread = new Thread(() -> sender.stream(socket, serverMedia,
                UUID.randomUUID(), streamCode, frameIds::getAndIncrement,
                () -> state.get() == SessionState.PLAYING,
                () -> audioMuted,
                this::showFrame,
                message -> {
                    if (videoSender == sender) {
                        if (screen) {
                            screenSharing = false;
                            screenPaused = false;
                            listener.onScreenSharing(false);
                        }
                        videoStatus(message);
                    }
                }), "video-sender");
        videoThread.setDaemon(true);
        videoStatus(status);
        videoThread.start();
        return reply;
    }

    public void stopScreenSharing() throws IOException {
        requireRole(ClientRole.STREAMER, "only streamers can stop screen sharing");
        if (!screenSharing) {
            return;
        }
        try {
            if (state.get() == SessionState.PLAYING) {
                pause();
            }
        } finally {
            stopVideo();
            screenSharing = false;
            screenPaused = false;
            listener.onScreenSharing(false);
            videoStatus("screen sharing stopped");
        }
    }

    private void videoStatus(String status) {
        System.out.println("[video] " + status);
        listener.onVideoStatus(status);
    }

    public void printStatistics() {
        if (role == ClientRole.STREAMER) {
            System.out.println(videoSender == null ? "[send] no clip started" : videoSender.statistics());
        } else {
            ClipPlayback playback = clipPlayback;
            if (playback != null) {
                System.out.println(playback.statistics());
            }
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
            tearingDown = true;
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
        if (readerRunning.get() && !tearingDown && state.get() != SessionState.CLOSED
                && ended.compareAndSet(false, true)) {
            System.out.println("[client] lost connection to the server");
            listener.onEnded("lost connection to the server");
        }
        replies.offer(EOF);
    }

    /** END [code=CODE] reason=REASON */
    private void handleEnd(String line) {
        String reason = extractField(line, "reason=");
        String message = switch (reason == null ? "" : reason) {
            case Protocol.END_STREAMER_LEFT -> "the streamer left, room closed";
            case Protocol.END_SERVER_SHUTDOWN -> "the server is shutting down";
            default -> "session ended by server" + (reason != null ? " (" + reason + ")" : "");
        };
        System.out.println("[client] " + message);
        ended.set(true);
        state.set(SessionState.CLOSED);
        listener.onEnded(message);
    }

    /**
     * Stream feed: only show while this viewer is PLAYING.
     */
    private void handleIncomingMsg(String line) {
        if (role != ClientRole.VIEWER || state.get() != SessionState.PLAYING) {
            return;
        }
        // MSG <timestamp> <text...>
        String[] parts = line.substring(Protocol.PUSH_MSG.length()).trim().split(" ", 2);
        if (parts.length < 2) {
            return;
        }
        System.out.println("[stream] " + parts[0] + "  " + parts[1]);
        listener.onStreamText(parseTime(parts[0]), parts[1]);
    }

    /**
     * Room chat: show for streamers and viewers, including while paused.
     * Format: CHATMSG <timestamp> <fromId> <STREAMER|VIEWER> <text...>
     */
    private void handleIncomingChat(String line) {
        String[] parts = line.substring(Protocol.PUSH_CHAT.length()).trim().split(" ", 4);
        if (parts.length < 4) {
            return;
        }
        boolean fromStreamer = parts[2].equals(ClientRole.STREAMER.name());
        System.out.println("[chat] " + parts[0] + "  " + parts[1]
                + (fromStreamer ? " (streamer)" : "") + ": " + parts[3]);
        listener.onChat(parseTime(parts[0]), parts[1], fromStreamer, parts[3]);
    }

    private static Instant parseTime(String raw) {
        try {
            return Instant.parse(raw);
        } catch (DateTimeParseException ex) {
            return Instant.now();
        }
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
        ClipPlayback playback = clipPlayback;
        if (playback == null) {
            return;
        }
        if (packet.isAudio()) {
            playback.accept(new AudioPacket(packet.clip(), packet.position(), packet.chunk()));
        } else {
            playback.accept(packet);
        }
    }

    /** Streamer preview of each frame it sends. */
    private void showFrame(byte[] jpeg) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(jpeg));
            if (image != null) {
                listener.onVideoFrame(image);
            }
        } catch (IOException ex) {
            System.err.println("[video] invalid frame: " + ex.getMessage());
        }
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
