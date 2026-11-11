package client;

import client.net.NetworkConfig;
import client.net.TcpConnection;
import client.net.UdpEndpoint;
import client.protocol.ControlCommand;
import client.session.ClientRole;
import client.session.SessionState;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Connects as a STREAMER (publishes a join code) or VIEWER (watches by code).
 * Then drives SETUP / PLAY / PAUSE / TEARDOWN. No media loop yet.
 */
public final class StreamClient implements AutoCloseable {

    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int DEFAULT_CODE_LEN = 6;

    private final NetworkConfig config;
    private final AtomicReference<SessionState> state =
            new AtomicReference<>(SessionState.DISCONNECTED);

    private TcpConnection control;
    private UdpEndpoint media;
    private String sessionId;
    private ClientRole role;
    private String streamCode;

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

        String hello = control.readLine();
        if (hello == null) {
            close();
            throw new IOException("server closed before HELLO");
        }
        sessionId = extractField(hello, "session=");
        state.set(SessionState.CONNECTED);
        System.out.println("[client] " + hello);
        System.out.println("[client] media UDP " + media.localAddress());
    }

    /**
     * Register as streamer. If {@code code} is null/blank, a random code is generated.
     */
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
        requireState(SessionState.JOINED);
        String reply = send(ControlCommand.SETUP.name() + " " + media.localPort());
        if (reply != null && reply.startsWith("OK ")) {
            state.set(SessionState.READY);
        }
        return reply;
    }

    public String play() throws IOException {
        requireState(SessionState.READY, SessionState.PLAYING);
        String reply = send(ControlCommand.PLAY.name());
        if (reply != null && reply.startsWith("OK ")) {
            state.set(SessionState.PLAYING);
        }
        return reply;
    }

    public String pause() throws IOException {
        requireState(SessionState.PLAYING);
        String reply = send(ControlCommand.PAUSE.name());
        if (reply != null && reply.startsWith("OK ")) {
            state.set(SessionState.READY);
        }
        return reply;
    }

    public String teardown() throws IOException {
        if (control == null || !control.isOpen()) {
            state.set(SessionState.CLOSED);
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

    private String send(String line) throws IOException {
        System.out.println("[client] >> " + line);
        control.writeLine(line);
        String reply = control.readLine();
        System.out.println("[client] << " + reply);
        return reply;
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
