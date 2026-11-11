package server.session;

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

    public void close() {
        open = false;
        viewers.clear();
    }
}
