package common.net;

import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Objects;

/**
 * Bound UDP socket for media traffic.
 */
public final class UdpEndpoint implements Closeable {

    private final DatagramSocket socket;

    public UdpEndpoint(DatagramSocket socket) {
        this.socket = Objects.requireNonNull(socket, "socket");
    }

    public static UdpEndpoint bind(String host, int port) throws IOException {
        InetAddress addr = "0.0.0.0".equals(host)
                ? InetAddress.getByAddress(new byte[] {0, 0, 0, 0})
                : InetAddress.getByName(host);
        DatagramSocket socket = new DatagramSocket(new InetSocketAddress(addr, port));
        try {
            // Absorb short scheduling delays while audio and video share this socket.
            socket.setReceiveBufferSize(1024 * 1024);
            return new UdpEndpoint(socket);
        } catch (IOException ex) {
            socket.close();
            throw ex;
        }
    }

    public static UdpEndpoint bindEphemeral() throws IOException {
        return bind("0.0.0.0", 0);
    }

    public int localPort() {
        return socket.getLocalPort();
    }

    public SocketAddress localAddress() {
        return socket.getLocalSocketAddress();
    }

    public DatagramPacket receive(byte[] buffer) throws IOException {
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        socket.receive(packet);
        return packet;
    }

    public void send(byte[] data, int offset, int length, SocketAddress destination)
            throws IOException {
        socket.send(new DatagramPacket(data, offset, length, destination));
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
