package stream.net;

import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketException;
import java.util.Objects;

/**
 * Bound UDP socket for future media (RTP) traffic.
 * Exposes raw send/receive only — no packet layout yet.
 */
public final class UdpEndpoint implements Closeable {

    private final DatagramSocket socket;

    public UdpEndpoint(DatagramSocket socket) {
        this.socket = Objects.requireNonNull(socket, "socket");
    }

    public static UdpEndpoint bind(String host, int port) throws SocketException, IOException {
        InetAddress addr = "0.0.0.0".equals(host)
                ? InetAddress.getByAddress(new byte[] {0, 0, 0, 0})
                : InetAddress.getByName(host);
        DatagramSocket socket = new DatagramSocket(new InetSocketAddress(addr, port));
        return new UdpEndpoint(socket);
    }

    public static UdpEndpoint bindEphemeral(String host) throws SocketException, IOException {
        return bind(host, 0);
    }

    public int localPort() {
        return socket.getLocalPort();
    }

    public SocketAddress localAddress() {
        return socket.getLocalSocketAddress();
    }

    public void setSoTimeout(int timeoutMs) throws SocketException {
        socket.setSoTimeout(timeoutMs);
    }

    /**
     * Receives into {@code buffer}; returns a view packet with actual length set.
     */
    public DatagramPacket receive(byte[] buffer) throws IOException {
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        socket.receive(packet);
        return packet;
    }

    public void send(byte[] data, int offset, int length, SocketAddress destination)
            throws IOException {
        DatagramPacket packet = new DatagramPacket(data, offset, length, destination);
        socket.send(packet);
    }

    public void send(byte[] data, SocketAddress destination) throws IOException {
        send(data, 0, data.length, destination);
    }

    public boolean isClosed() {
        return socket.isClosed();
    }

    @Override
    public void close() {
        socket.close();
    }
}
