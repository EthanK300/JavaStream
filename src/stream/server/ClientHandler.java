package stream.server;

import stream.net.TcpConnection;
import stream.net.UdpEndpoint;
import stream.protocol.ControlCommand;
import stream.protocol.ControlMessage;
import stream.session.SessionState;
import stream.session.StreamSession;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Owns one accepted TCP control connection and its StreamSession.
 * Reads newline-delimited control commands; does not touch media bytes.
 */
public final class ClientHandler implements Runnable {

    private final TcpConnection connection;
    private final UdpEndpoint mediaEndpoint;
    private final StreamSession session;
    private final AtomicBoolean running = new AtomicBoolean(true);

    public ClientHandler(TcpConnection connection, UdpEndpoint mediaEndpoint) {
        this.connection = connection;
        this.mediaEndpoint = mediaEndpoint;
        this.session = new StreamSession(UUID.randomUUID().toString());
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
                    + " session=" + session.sessionId());
        }
    }

    private void handle(ControlMessage message) throws IOException {
        ControlCommand cmd = message.command();
        switch (cmd) {
            case SETUP -> handleSetup(message.argument());
            case PLAY -> handlePlay();
            case PAUSE -> handlePause();
            case TEARDOWN -> handleTeardown();
            case UNKNOWN -> connection.writeLine("ERR UNKNOWN_COMMAND");
        }
    }

    private void handleSetup(String argument) throws IOException {
        if (session.state() != SessionState.INIT) {
            connection.writeLine("ERR INVALID_STATE " + session.state());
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

        // Media host = control peer IP; port is client-supplied for later UDP.
        InetSocketAddress mediaAddr = new InetSocketAddress(
                connection.remoteSocketAddress().getAddress(), clientPort);
        if (!session.setup(mediaAddr, clientPort)) {
            connection.writeLine("ERR SETUP_FAILED");
            return;
        }
        connection.writeLine("OK SETUP session=" + session.sessionId()
                + " clientMedia=" + mediaAddr
                + " serverMediaPort=" + mediaEndpoint.localPort());
    }

    private void handlePlay() throws IOException {
        if (!session.play()) {
            connection.writeLine("ERR INVALID_STATE " + session.state());
            return;
        }
        // Media pumping will attach here later.
        connection.writeLine("OK PLAY state=" + session.state());
    }

    private void handlePause() throws IOException {
        if (!session.pause()) {
            connection.writeLine("ERR INVALID_STATE " + session.state());
            return;
        }
        connection.writeLine("OK PAUSE state=" + session.state());
    }

    private void handleTeardown() throws IOException {
        connection.writeLine("OK TEARDOWN");
        running.set(false);
        session.close();
        connection.close();
    }

    public void shutdown() {
        running.set(false);
        session.close();
        try {
            connection.close();
        } catch (IOException ignored) {
            // closing
        }
    }
}
