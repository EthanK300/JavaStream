package common.net;

import common.protocol.Protocol;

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
 * Line-oriented wrapper around a connected TCP socket for the control channel.
 * Reads are bounded by {@link Protocol#MAX_LINE_LENGTH}; writes are serialized.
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
        try {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setTcpNoDelay(true);
            return new TcpConnection(socket);
        } catch (IOException ex) {
            socket.close();
            throw ex;
        }
    }

    public String remoteAddress() {
        return socket.getRemoteSocketAddress() != null
                ? socket.getRemoteSocketAddress().toString()
                : "unknown";
    }

    public InetSocketAddress remoteSocketAddress() {
        return (InetSocketAddress) socket.getRemoteSocketAddress();
    }

    /**
     * Reads one {@code \n}-terminated line (a trailing {@code \r} is dropped).
     * @return the line, or null on EOF
     * @throws IOException if the line exceeds {@link Protocol#MAX_LINE_LENGTH}
     */
    public String readLine() throws IOException {
        StringBuilder sb = new StringBuilder();
        while (true) {
            int c = in.read();
            if (c < 0) {
                return sb.length() == 0 ? null : sb.toString();
            }
            if (c == '\n') {
                int len = sb.length();
                if (len > 0 && sb.charAt(len - 1) == '\r') {
                    sb.setLength(len - 1);
                }
                return sb.toString();
            }
            if (sb.length() >= Protocol.MAX_LINE_LENGTH) {
                throw new IOException("control line exceeds " + Protocol.MAX_LINE_LENGTH + " chars");
            }
            sb.append((char) c);
        }
    }

    public synchronized void writeLine(String line) throws IOException {
        out.write(line);
        out.write('\n');
        out.flush();
    }

    public boolean isOpen() {
        return socket.isConnected() && !socket.isClosed();
    }

    /**
     * Closes the socket directly: closing the reader first would block on its
     * lock while another thread is parked in {@link #readLine()}.
     */
    @Override
    public void close() throws IOException {
        socket.close();
    }
}
