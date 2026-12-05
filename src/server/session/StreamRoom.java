package server.session;

import java.io.IOException;
import java.net.SocketAddress;
import server.net.UdpEndpoint;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One live stream identified by a short join code.
 * Holds the streamer session and any attached viewers.
 */
public final class StreamRoom {

    private final String code;
    private final StreamSession streamer;
    private final Set<StreamSession> viewers = ConcurrentHashMap.newKeySet();
    private volatile boolean open = true;

    public StreamRoom(String code, StreamSession streamer) {
        this.code = Objects.requireNonNull(code, "code");
        this.streamer = Objects.requireNonNull(streamer, "streamer");
    }

    public String code() {
        return code;
    }

    public StreamSession streamer() {
        return streamer;
    }

    public boolean isOpen() {
        return open;
    }

    public boolean addViewer(StreamSession viewer) {
        if (!open) {
            return false;
        }
        return viewers.add(viewer);
    }

    public void removeViewer(StreamSession viewer) {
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
        String payload = "MSG " + Instant.now() + " " + text;
        int delivered = 0;
        for (StreamSession viewer : viewers) {
            if (viewer.state() != SessionState.PLAYING) {
                continue;
            }
            try {
                viewer.sendLine(payload);
                delivered++;
            } catch (IOException ex) {
                System.err.println("[room] failed to deliver to "
                        + viewer.sessionId() + ": " + ex.getMessage());
            }
        }
        return delivered;
    }

    /**
     * Room chat: deliver to every viewer in this room, including paused ones.
     * @return number of viewers that received the message
     */
    public int broadcastChat(String fromId, String text) {
        String payload = "CHATMSG " + Instant.now() + " " + fromId + " " + text;
        int delivered = 0;
        for (StreamSession viewer : viewers) {
            try {
                viewer.sendLine(payload);
                delivered++;
            } catch (IOException ex) {
                System.err.println("[room] chat failed to "
                        + viewer.sessionId() + ": " + ex.getMessage());
            }
        }
        return delivered;
    }

    public void close() {
        open = false;
        viewers.clear();
    }

    public void relayVideo(byte[] data, int length, UdpEndpoint endpoint) {
        for (StreamSession viewer : viewers) {
            SocketAddress destination = viewer.clientMediaAddress();
            if (viewer.state() != SessionState.PLAYING || destination == null) {
                continue;
            }
            try {
                endpoint.send(data, 0, length, destination);
            } catch (IOException ex) {
                System.err.println("[room] video delivery failed: " + ex.getMessage());
            }
        }
    }
}
