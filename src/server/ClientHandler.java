package server;

import common.cli.ArgParser;
import common.net.TcpConnection;
import common.net.UdpEndpoint;
import common.protocol.ControlCommand;
import common.protocol.ControlMessage;
import common.protocol.Protocol;
import common.protocol.StreamCode;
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
import java.util.function.Consumer;

/**
 * Owns one accepted TCP control connection and its StreamSession.
 * Clients claim STREAM/WATCH, then PLAY (and optionally SETUP), and streamers
 * can push TEXT lines to playing viewers. When a streamer leaves, its room is
 * closed and every viewer is sent END and disconnected. Server shutdown sends
 * END to every client before disconnecting it.
 */
public final class ClientHandler implements Runnable {

    private final TcpConnection connection;
    private final UdpEndpoint mediaEndpoint;
    private final StreamRegistry registry;
    private final StreamSession session;
    private final Consumer<ClientHandler> onExit;
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final AtomicBoolean endSent = new AtomicBoolean(false);
    private volatile StreamRoom room;

    /**
     * @param onExit called once when this handler's connection is finished
     */
    public ClientHandler(
            TcpConnection connection,
            UdpEndpoint mediaEndpoint,
            StreamRegistry registry,
            Consumer<ClientHandler> onExit) {
        this.connection = connection;
        this.mediaEndpoint = mediaEndpoint;
        this.registry = registry;
        this.onExit = onExit;
        this.session = new StreamSession(UUID.randomUUID().toString());
        this.session.setOutbound(connection::writeLine);
        this.session.setRoomClosedListener(this::onRoomClosed);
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
            System.out.println("[handler] disconnected " + peer
                    + " session=" + session.sessionId()
                    + " role=" + session.role()
                    + " code=" + session.streamCode());
            shutdown();
            onExit.accept(this);
        }
    }

    private void handle(ControlMessage message) throws IOException {
        ControlCommand cmd = message.command();
        if (!message.hasValidArity()) {
            connection.writeLine(cmd.requiresArgument()
                    ? "ERR MISSING_ARGUMENT " + cmd
                    : "ERR UNEXPECTED_ARGUMENT " + cmd);
            return;
        }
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

    private boolean requireNoRole() throws IOException {
        if (session.role() != ClientRole.NONE) {
            connection.writeLine("ERR ROLE_ALREADY_SET " + session.role());
            return false;
        }
        if (session.state() != SessionState.INIT) {
            connection.writeLine("ERR INVALID_STATE " + session.state());
            return false;
        }
        return true;
    }

    private StreamRoom requireOpenRoom() throws IOException {
        if (session.role() == ClientRole.NONE) {
            connection.writeLine("ERR ROLE_REQUIRED");
            return null;
        }
        StreamRoom current = room;
        if (current == null || !current.isOpen()) {
            connection.writeLine("ERR STREAM_GONE");
            return null;
        }
        return current;
    }

    private void handleStream(String codeArg) throws IOException {
        if (!requireNoRole()) {
            return;
        }
        Optional<String> code = StreamCode.parse(codeArg);
        if (code.isEmpty()) {
            connection.writeLine("ERR BAD_CODE");
            return;
        }
        Optional<StreamRoom> created = registry.createRoom(code.get(), session);
        if (created.isEmpty()) {
            connection.writeLine("ERR CODE_TAKEN");
            return;
        }
        if (!session.claimRole(ClientRole.STREAMER, code.get())) {
            registry.removeRoom(created.get());
            connection.writeLine("ERR ROLE_CLAIM_FAILED");
            return;
        }
        room = created.get();
        System.out.println("[handler] STREAMER code=" + code.get() + " session=" + session.sessionId());
        connection.writeLine("OK STREAM role=STREAMER code=" + code.get()
                + " session=" + session.sessionId()
                + " maxViewers=" + room.maxViewers());
    }

    private void handleWatch(String codeArg) throws IOException {
        if (!requireNoRole()) {
            return;
        }
        Optional<String> code = StreamCode.parse(codeArg);
        if (code.isEmpty()) {
            connection.writeLine("ERR BAD_CODE");
            return;
        }
        Optional<StreamRoom> found = registry.findOpenRoom(code.get());
        if (found.isEmpty()) {
            connection.writeLine("ERR UNKNOWN_CODE");
            return;
        }
        StreamRoom target = found.get();
        switch (target.addViewer(session)) {
            case FULL -> {
                connection.writeLine("ERR ROOM_FULL max=" + target.maxViewers());
                return;
            }
            case CLOSED -> {
                connection.writeLine("ERR STREAM_CLOSED");
                return;
            }
            case JOINED -> { }
        }
        if (!session.claimRole(ClientRole.VIEWER, target.code())) {
            target.removeViewer(session);
            connection.writeLine("ERR ROLE_CLAIM_FAILED");
            return;
        }
        room = target;
        System.out.println("[handler] VIEWER code=" + target.code()
                + " session=" + session.sessionId()
                + " viewers=" + target.viewerCount() + "/" + target.maxViewers());
        connection.writeLine("OK WATCH role=VIEWER code=" + target.code()
                + " session=" + session.sessionId()
                + " viewers=" + target.viewerCount());
    }

    private void handleSetup(String argument) throws IOException {
        StreamRoom current = requireOpenRoom();
        if (current == null) {
            return;
        }
        int clientPort;
        try {
            clientPort = ArgParser.parseInt("port", argument, 1, 65535);
        } catch (IllegalArgumentException ex) {
            connection.writeLine("ERR BAD_PORT");
            return;
        }

        InetSocketAddress mediaAddr = new InetSocketAddress(
                connection.remoteSocketAddress().getAddress(), clientPort);
        if (session.role() == ClientRole.STREAMER
                && !registry.bindStreamerMedia(current, mediaAddr)) {
            connection.writeLine("ERR MEDIA_ADDRESS_IN_USE");
            return;
        }
        if (!session.setup(mediaAddr)) {
            connection.writeLine("ERR SETUP_FAILED");
            return;
        }
        connection.writeLine("OK SETUP role=" + session.role()
                + " code=" + session.streamCode()
                + " clientMedia=" + mediaAddr
                + " serverMediaPort=" + mediaEndpoint.localPort());
    }

    private void handlePlay() throws IOException {
        if (requireOpenRoom() == null) {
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
        StreamRoom current = requireOpenRoom();
        if (current == null) {
            return;
        }
        if (!Protocol.isValidMessage(text)) {
            connection.writeLine("ERR BAD_TEXT");
            return;
        }
        int delivered = current.broadcastText(text);
        connection.writeLine("OK TEXT delivered=" + delivered);
    }

    private void handleChat(String text) throws IOException {
        if (session.role() != ClientRole.VIEWER) {
            connection.writeLine("ERR VIEWER_ONLY");
            return;
        }
        StreamRoom current = requireOpenRoom();
        if (current == null) {
            return;
        }
        if (!Protocol.isValidMessage(text)) {
            connection.writeLine("ERR BAD_TEXT");
            return;
        }
        String fromId = shortId(session.sessionId());
        int delivered = current.broadcastChat(fromId, text);
        connection.writeLine("OK CHAT delivered=" + delivered);
    }

    private static String shortId(String sessionId) {
        String compact = sessionId.replace("-", "");
        return compact.length() <= 8 ? compact : compact.substring(0, 8);
    }

    private void handleTeardown() throws IOException {
        connection.writeLine("OK TEARDOWN");
        shutdown();
    }

    /**
     * Invoked (from the streamer's thread) when this viewer's room is closed.
     */
    private void onRoomClosed(String code) {
        room = null;
        sendEnd(Protocol.END_STREAMER_LEFT);
        System.out.println("[handler] evicting viewer session=" + session.sessionId()
                + " code=" + code);
        shutdown();
    }

    /** First phase of server shutdown: tell the client why it is about to be disconnected. */
    public void notifyServerShutdown() {
        sendEnd(Protocol.END_SERVER_SHUTDOWN);
    }

    /** Sends at most one END per connection, so the first reason given is the one the client sees. */
    private void sendEnd(String reason) {
        if (!endSent.compareAndSet(false, true)) {
            return;
        }
        String code = session.streamCode();
        try {
            connection.writeLine(Protocol.PUSH_END
                    + (code != null ? " code=" + code : "")
                    + " reason=" + reason);
        } catch (IOException ignored) {
            // client already gone
        }
    }

    private void leaveRoom() {
        StreamRoom current = room;
        room = null;
        if (current == null) {
            return;
        }
        if (session.role() == ClientRole.STREAMER) {
            System.out.println("[handler] closing room code=" + current.code()
                    + " viewers=" + current.viewerCount());
            registry.removeRoom(current);
        } else if (session.role() == ClientRole.VIEWER) {
            current.removeViewer(session);
        }
    }

    public void shutdown() {
        if (!running.getAndSet(false)) {
            return;
        }
        leaveRoom();
        session.close();
        try {
            connection.close();
        } catch (IOException ignored) {
            // closing
        }
    }
}
