package server;

import server.net.TcpConnection;
import server.net.UdpEndpoint;
import server.protocol.ControlCommand;
import server.protocol.ControlMessage;
import server.session.ClientRole;
import server.session.SessionState;
import server.session.StreamRegistry;
import server.session.StreamRoom;
import server.session.StreamSession;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Owns one accepted TCP control connection and its StreamSession.
 * Clients claim STREAM/WATCH, then PLAY (and optionally SETUP), and streamers
 * can push TEXT lines to playing viewers.
 */
public final class ClientHandler implements Runnable {

    private final TcpConnection connection;
    private final UdpEndpoint mediaEndpoint;
    private final StreamRegistry registry;
    private final StreamSession session;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private volatile StreamRoom room;

    public ClientHandler(
            TcpConnection connection,
            UdpEndpoint mediaEndpoint,
            StreamRegistry registry) {
        this.connection = connection;
        this.mediaEndpoint = mediaEndpoint;
        this.registry = registry;
        this.session = new StreamSession(UUID.randomUUID().toString());
        this.session.setOutbound(connection::writeLine);
    }

    public StreamSession session() {
        return session;
    }

    @Override
    public void run() {
        String peer = connection.remoteAddress();
        System.out.println("[handler] connected " + peer + " session=" + session.sessionId());
        try {
            connection.writeLine("OK HELLO session=" + session.sessionId()
                    + " mediaPort=" + mediaEndpoint.localPort());
            while (running.get() && connection.isOpen()) {
                String line = connection.readLine();
                if (line == null) {
                    break;
                }
                handle(ControlMessage.parseLine(line));
            }
        } catch (IOException ex) {
            if (running.get()) {
                System.err.println("[handler] I/O error from " + peer + ": " + ex.getMessage());
            }
        } finally {
            shutdown();
            System.out.println("[handler] disconnected " + peer
                    + " session=" + session.sessionId()
                    + " role=" + session.role()
                    + " code=" + session.streamCode());
        }
    }

    private void handle(ControlMessage message) throws IOException {
        ControlCommand cmd = message.command();
        switch (cmd) {
            case STREAM -> handleStream(message.argument());
            case WATCH -> handleWatch(message.argument());
            case SETUP -> handleSetup(message.argument());
            case PLAY -> handlePlay();
            case PAUSE -> handlePause();
            case TEXT -> handleText(message.argument());
            case CHAT -> handleChat(message.argument());
            case TEARDOWN -> handleTeardown();
            case UNKNOWN -> connection.writeLine("ERR UNKNOWN_COMMAND");
        }
    }

    private void handleStream(String codeArg) throws IOException {
        if (session.role() != ClientRole.NONE) {
            connection.writeLine("ERR ROLE_ALREADY_SET " + session.role());
            return;
        }
        if (session.state() != SessionState.INIT) {
            connection.writeLine("ERR INVALID_STATE " + session.state());
            return;
        }
        if (codeArg == null || codeArg.isBlank()) {
            connection.writeLine("ERR STREAM_REQUIRES_CODE");
            return;
        }

        String code = StreamRegistry.normalizeCode(codeArg);
        if (!StreamRegistry.isValidCode(code)) {
            connection.writeLine("ERR BAD_CODE");
            return;
        }
        if (registry.isCodeTaken(code)) {
            connection.writeLine("ERR CODE_TAKEN");
            return;
        }
        if (!session.claimRole(ClientRole.STREAMER, code)) {
            connection.writeLine("ERR ROLE_CLAIM_FAILED");
            return;
        }

        Optional<StreamRoom> created = registry.createRoom(code, session);
        if (created.isEmpty()) {
            connection.writeLine("ERR CODE_TAKEN");
            running.set(false);
            connection.close();
            return;
        }
        room = created.get();
        System.out.println("[handler] STREAMER code=" + code + " session=" + session.sessionId());
        connection.writeLine("OK STREAM role=STREAMER code=" + code
                + " session=" + session.sessionId());
    }

    private void handleWatch(String codeArg) throws IOException {
        if (session.role() != ClientRole.NONE) {
            connection.writeLine("ERR ROLE_ALREADY_SET " + session.role());
            return;
        }
        if (session.state() != SessionState.INIT) {
            connection.writeLine("ERR INVALID_STATE " + session.state());
            return;
        }
        if (codeArg == null || codeArg.isBlank()) {
            connection.writeLine("ERR WATCH_REQUIRES_CODE");
            return;
        }

        String code = StreamRegistry.normalizeCode(codeArg);
        Optional<StreamRoom> found = registry.findOpenRoom(code);
        if (found.isEmpty()) {
            connection.writeLine("ERR UNKNOWN_CODE");
            return;
        }
        StreamRoom target = found.get();
        if (!session.claimRole(ClientRole.VIEWER, target.code())) {
            connection.writeLine("ERR ROLE_CLAIM_FAILED");
            return;
        }
        if (!target.addViewer(session)) {
            connection.writeLine("ERR STREAM_CLOSED");
            return;
        }
        room = target;
        System.out.println("[handler] VIEWER code=" + target.code()
                + " session=" + session.sessionId()
                + " viewers=" + target.viewerCount());
        connection.writeLine("OK WATCH role=VIEWER code=" + target.code()
                + " session=" + session.sessionId()
                + " viewers=" + target.viewerCount());
    }

    private void handleSetup(String argument) throws IOException {
        if (session.role() == ClientRole.NONE) {
            connection.writeLine("ERR ROLE_REQUIRED");
            return;
        }
        if (room == null || !room.isOpen()) {
            connection.writeLine("ERR STREAM_GONE");
            return;
        }
        if (argument == null) {
            connection.writeLine("ERR SETUP_REQUIRES_CLIENT_MEDIA_PORT");
            return;
        }

        int clientPort;
        try {
            clientPort = Integer.parseInt(argument.trim());
        } catch (NumberFormatException ex) {
            connection.writeLine("ERR BAD_PORT");
            return;
        }
        if (clientPort < 1 || clientPort > 65535) {
            connection.writeLine("ERR BAD_PORT");
            return;
        }

        InetSocketAddress mediaAddr = new InetSocketAddress(
                connection.remoteSocketAddress().getAddress(), clientPort);
        if (!session.setup(mediaAddr, clientPort)) {
            connection.writeLine("ERR SETUP_FAILED");
            return;
        }
        connection.writeLine("OK SETUP role=" + session.role()
                + " code=" + session.streamCode()
                + " clientMedia=" + mediaAddr
                + " serverMediaPort=" + mediaEndpoint.localPort());
    }

    private void handlePlay() throws IOException {
        if (session.role() == ClientRole.NONE) {
            connection.writeLine("ERR ROLE_REQUIRED");
            return;
        }
        if (room == null || !room.isOpen()) {
            connection.writeLine("ERR STREAM_GONE");
            return;
        }
        if (!session.play()) {
            connection.writeLine("ERR INVALID_STATE " + session.state());
            return;
        }
        connection.writeLine("OK PLAY role=" + session.role()
                + " state=" + session.state());
    }

    private void handlePause() throws IOException {
        if (session.role() == ClientRole.NONE) {
            connection.writeLine("ERR ROLE_REQUIRED");
            return;
        }
        if (!session.pause()) {
            connection.writeLine("ERR INVALID_STATE " + session.state());
            return;
        }
        connection.writeLine("OK PAUSE role=" + session.role()
                + " state=" + session.state());
    }

    private void handleText(String text) throws IOException {
        if (session.role() != ClientRole.STREAMER) {
            connection.writeLine("ERR STREAMER_ONLY");
            return;
        }
        if (room == null || !room.isOpen()) {
            connection.writeLine("ERR STREAM_GONE");
            return;
        }
        if (text == null || text.isEmpty()) {
            connection.writeLine("ERR EMPTY_TEXT");
            return;
        }
        int delivered = room.broadcastText(text);
        connection.writeLine("OK TEXT delivered=" + delivered);
    }

    private void handleChat(String text) throws IOException {
        if (session.role() != ClientRole.VIEWER) {
            connection.writeLine("ERR VIEWER_ONLY");
            return;
        }
        if (room == null || !room.isOpen()) {
            connection.writeLine("ERR STREAM_GONE");
            return;
        }
        if (text == null || text.isEmpty()) {
            connection.writeLine("ERR EMPTY_CHAT");
            return;
        }
        String fromId = shortId(session.sessionId());
        int delivered = room.broadcastChat(fromId, text);
        connection.writeLine("OK CHAT delivered=" + delivered);
    }

    private static String shortId(String sessionId) {
        String compact = sessionId.replace("-", "");
        return compact.length() <= 8 ? compact : compact.substring(0, 8);
    }

    private void handleTeardown() throws IOException {
        connection.writeLine("OK TEARDOWN");
        running.set(false);
        leaveRoom();
        session.close();
        connection.close();
    }

    private void leaveRoom() {
        if (room == null) {
            return;
        }
        if (session.role() == ClientRole.STREAMER) {
            registry.removeRoom(session.streamCode());
            System.out.println("[handler] room closed code=" + session.streamCode());
        } else if (session.role() == ClientRole.VIEWER) {
            room.removeViewer(session);
        }
        room = null;
    }

    public void shutdown() {
        running.set(false);
        leaveRoom();
        session.close();
        try {
            connection.close();
        } catch (IOException ignored) {
            // closing
        }
    }
}
