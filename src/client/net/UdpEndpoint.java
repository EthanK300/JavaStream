package client.net;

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
 * Local UDP socket for receiving future media traffic.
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

    public static UdpEndpoint bindEphemeral() throws SocketException, IOException {
        return bind("0.0.0.0", 0);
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

    public DatagramPacket receive(byte[] buffer) throws IOException {
        DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
        socket.receive(packet);
        return packet;
    }

    public boolean isClosed() {
        return socket.isClosed();
    }

    public void send(byte[] data, SocketAddress destination) throws IOException {
        socket.send(new DatagramPacket(data, data.length, destination));
    }

    @Override
    public void close() {
        socket.close();
    }
}
