package server.session;

import common.net.UdpEndpoint;
import common.protocol.Protocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One live stream identified by a short join code.
 * Holds the streamer session and up to {@code maxViewers} attached viewers.
 */
public final class StreamRoom {

    public enum JoinResult { JOINED, FULL, CLOSED }

    private final String code;
    private final StreamSession streamer;
    private final int maxViewers;
    private final Set<StreamSession> viewers = ConcurrentHashMap.newKeySet();
    private volatile boolean open = true;

    public StreamRoom(String code, StreamSession streamer, int maxViewers) {
        this.code = Objects.requireNonNull(code, "code");
        this.streamer = Objects.requireNonNull(streamer, "streamer");
        if (maxViewers < 1) {
            throw new IllegalArgumentException("maxViewers must be >= 1");
        }
        this.maxViewers = maxViewers;
    }

    public String code() {
        return code;
    }

    public StreamSession streamer() {
        return streamer;
    }

    public int maxViewers() {
        return maxViewers;
    }

    public boolean isOpen() {
        return open;
    }

    public synchronized JoinResult addViewer(StreamSession viewer) {
        if (!open) {
            return JoinResult.CLOSED;
        }
        if (viewers.contains(viewer)) {
            return JoinResult.JOINED;
        }
        if (viewers.size() >= maxViewers) {
            return JoinResult.FULL;
        }
        viewers.add(viewer);
        return JoinResult.JOINED;
    }

    public synchronized void removeViewer(StreamSession viewer) {
        viewers.remove(viewer);
    }

    public int viewerCount() {
        return viewers.size();
    }

    /**
     * Push a stream text line to viewers currently in PLAYING. Paused viewers are skipped.
     * @return number of viewers that received the message
     */
    public int broadcastText(String text) {
        String payload = Protocol.PUSH_MSG + " " + Instant.now() + " " + text;
        int delivered = 0;
        for (StreamSession viewer : viewers) {
            if (viewer.state() != SessionState.PLAYING) {
                continue;
            }
            if (deliver(viewer, payload)) {
                delivered++;
            }
        }
        return delivered;
    }

    /**
     * Deliver room chat to the streamer and all viewers, including the sender
     * and paused participants.
     * @return number of participants that received the message
     */
    public int broadcastChat(String fromId, ClientRole fromRole, String text) {
        String payload = Protocol.PUSH_CHAT + " " + Instant.now() + " " + fromId
                + " " + fromRole + " " + text;
        int delivered = deliver(streamer, payload) ? 1 : 0;
        for (StreamSession viewer : viewers) {
            if (deliver(viewer, payload)) {
                delivered++;
            }
        }
        return delivered;
    }

    /**
     * Relay one already-authenticated media datagram to every viewer that is
     * PLAYING and has completed SETUP.
     * @return number of viewers the datagram was sent to
     */
    public int forwardMedia(UdpEndpoint endpoint, byte[] data, int offset, int length) {
        int delivered = 0;
        for (StreamSession viewer : viewers) {
            InetSocketAddress dest = viewer.clientMediaAddress();
            if (dest == null || viewer.state() != SessionState.PLAYING) {
                continue;
            }
            try {
                endpoint.send(data, offset, length, dest);
                delivered++;
            } catch (IOException ex) {
                System.err.println("[room] media send to " + viewer.sessionId()
                        + " failed: " + ex.getMessage());
            }
        }
        return delivered;
    }

    /**
     * Closes the room and tells every viewer it has ended. Idempotent.
     */
    public void close() {
        List<StreamSession> evicted;
        synchronized (this) {
            if (!open) {
                return;
            }
            open = false;
            evicted = new ArrayList<>(viewers);
            viewers.clear();
        }
        for (StreamSession viewer : evicted) {
            viewer.notifyRoomClosed(code);
        }
    }

    private static boolean deliver(StreamSession viewer, String line) {
        try {
            viewer.sendLine(line);
            return true;
        } catch (IOException ex) {
            System.err.println("[room] failed to deliver to "
                    + viewer.sessionId() + ": " + ex.getMessage());
            return false;
        }
    }
}
