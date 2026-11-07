package stream.net;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Thin wrapper around a connected TCP socket for the control channel.
 * Line-oriented I/O; no protocol framing beyond newline-delimited text.
 */
public final class TcpConnection implements Closeable {

    private final Socket socket;
    private final BufferedReader in;
    private final BufferedWriter out;

    public TcpConnection(Socket socket) throws IOException {
        this.socket = Objects.requireNonNull(socket, "socket");
        this.in = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        this.out = new BufferedWriter(
                new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
    }

    public static TcpConnection connect(String host, int port, int timeoutMs) throws IOException {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), timeoutMs);
        return new TcpConnection(socket);
    }

    public String remoteAddress() {
        return socket.getRemoteSocketAddress() != null
                ? socket.getRemoteSocketAddress().toString()
                : "unknown";
    }

    public InetSocketAddress remoteSocketAddress() {
        return (InetSocketAddress) socket.getRemoteSocketAddress();
    }

    public String localAddress() {
        return socket.getLocalSocketAddress() != null
                ? socket.getLocalSocketAddress().toString()
                : "unknown";
    }

    /**
     * Blocks until a full line is available, or returns null on EOF.
     */
    public String readLine() throws IOException {
        return in.readLine();
    }

    /**
     * Writes a line and flushes so the peer sees it promptly.
     */
    public void writeLine(String line) throws IOException {
        out.write(line);
        out.write('\n');
        out.flush();
    }

    public boolean isOpen() {
        return socket.isConnected() && !socket.isClosed();
    }

    @Override
    public void close() throws IOException {
        try {
            in.close();
        } finally {
            try {
                out.close();
            } finally {
                socket.close();
            }
        }
    }
}
