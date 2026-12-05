package server.media;

import common.net.UdpEndpoint;
import common.protocol.MediaPacket;
import server.session.SessionState;
import server.session.StreamRegistry;
import server.session.StreamRoom;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.util.Optional;

/**
 * Reads media datagrams from the shared UDP endpoint, authenticates each one
 * against the streamer registry (source address + room code), and fans it out
 * to that room's playing viewers. Everything else is dropped.
 */
public final class MediaRelay implements Runnable {

    private static final long DROP_LOG_INTERVAL_MS = 1_000;

    private final UdpEndpoint endpoint;
    private final StreamRegistry registry;

    private long dropped;
    private long lastDropLogMs;

    public MediaRelay(UdpEndpoint endpoint, StreamRegistry registry) {
        this.endpoint = endpoint;
        this.registry = registry;
    }

    @Override
    public void run() {
        byte[] buffer = new byte[MediaPacket.MAX_DATAGRAM];
        while (!endpoint.isClosed()) {
            DatagramPacket packet;
            try {
                packet = endpoint.receive(buffer);
            } catch (IOException ex) {
                if (!endpoint.isClosed()) {
                    System.err.println("[relay] receive failed: " + ex.getMessage());
                }
                continue;
            }
            relay(packet);
        }
    }

    private void relay(DatagramPacket packet) {
        InetSocketAddress source = (InetSocketAddress) packet.getSocketAddress();
        Optional<String> code = MediaPacket.readCode(
                packet.getData(), packet.getOffset(), packet.getLength());
        if (code.isEmpty()) {
            drop(source, "malformed");
            return;
        }
        Optional<StreamRoom> room = registry.findMediaRoom(source, code.get());
        if (room.isEmpty()) {
            drop(source, "unauthorized for code=" + code.get());
            return;
        }
        if (room.get().streamer().state() != SessionState.PLAYING) {
            drop(source, "streamer not playing code=" + code.get());
            return;
        }
        room.get().forwardMedia(endpoint, packet.getData(), packet.getOffset(), packet.getLength());
    }

    private void drop(InetSocketAddress source, String reason) {
        dropped++;
        long now = System.currentTimeMillis();
        if (now - lastDropLogMs >= DROP_LOG_INTERVAL_MS) {
            lastDropLogMs = now;
            System.err.println("[relay] dropped packet from " + source
                    + " (" + reason + "), total dropped=" + dropped);
        }
    }
}
