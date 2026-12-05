package server.session;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Per-client session bookkeeping: role, stream code, state, media address,
 * an outbound sink for server-pushed lines, and a hook fired when the
 * session's room is closed out from under it.
 */
public final class StreamSession {

    @FunctionalInterface
    public interface Outbound {
        void sendLine(String line) throws IOException;
    }

    @FunctionalInterface
    public interface RoomClosedListener {
        void onRoomClosed(String code);
    }

    private final String sessionId;
    private final AtomicReference<SessionState> state =
            new AtomicReference<>(SessionState.INIT);
    private volatile ClientRole role = ClientRole.NONE;
    private volatile String streamCode;
    private volatile InetSocketAddress clientMediaAddress;
    private volatile Outbound outbound;
    private volatile RoomClosedListener roomClosedListener;

    public StreamSession(String sessionId) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
    }

    public String sessionId() {
        return sessionId;
    }

    public SessionState state() {
        return state.get();
    }

    public ClientRole role() {
        return role;
    }

    public String streamCode() {
        return streamCode;
    }

    public InetSocketAddress clientMediaAddress() {
        return clientMediaAddress;
    }

    public void setOutbound(Outbound outbound) {
        this.outbound = outbound;
    }

    public void setRoomClosedListener(RoomClosedListener listener) {
        this.roomClosedListener = listener;
    }

    public void sendLine(String line) throws IOException {
        Outbound sink = outbound;
        if (sink == null) {
            throw new IOException("no outbound sink for session " + sessionId);
        }
        sink.sendLine(line);
    }

    void notifyRoomClosed(String code) {
        RoomClosedListener listener = roomClosedListener;
        if (listener != null) {
            listener.onRoomClosed(code);
        }
    }

    public boolean claimRole(ClientRole role, String streamCode) {
        Objects.requireNonNull(role, "role");
        if (role == ClientRole.NONE) {
            return false;
        }
        if (state.get() != SessionState.INIT || this.role != ClientRole.NONE) {
            return false;
        }
        this.role = role;
        this.streamCode = streamCode;
        return true;
    }

    public boolean setup(InetSocketAddress mediaAddress) {
        if (role == ClientRole.NONE) {
            return false;
        }
        SessionState current = state.get();
        if (current == SessionState.CLOSED) {
            return false;
        }
        this.clientMediaAddress = mediaAddress;
        if (current == SessionState.PLAYING) {
            return true;
        }
        return state.compareAndSet(SessionState.INIT, SessionState.READY)
                || state.get() == SessionState.READY;
    }

    /**
     * PLAY is allowed from INIT (after role claim) or READY — SETUP optional for text mode.
     */
    public boolean play() {
        if (role == ClientRole.NONE) {
            return false;
        }
        while (true) {
            SessionState current = state.get();
            if (current == SessionState.PLAYING) {
                return true;
            }
            if (current == SessionState.INIT || current == SessionState.READY) {
                if (state.compareAndSet(current, SessionState.PLAYING)) {
                    return true;
                }
                continue;
            }
            return false;
        }
    }

    public boolean pause() {
        SessionState current = state.get();
        if (current == SessionState.READY || current == SessionState.INIT) {
            return state.compareAndSet(current, SessionState.READY) || state.get() == SessionState.READY;
        }
        return state.compareAndSet(SessionState.PLAYING, SessionState.READY);
    }

    public void close() {
        state.set(SessionState.CLOSED);
        clientMediaAddress = null;
        outbound = null;
        roomClosedListener = null;
    }

    @Override
    public String toString() {
        return "StreamSession{id=" + sessionId
                + ", role=" + role
                + ", code=" + streamCode
                + ", state=" + state.get()
                + ", media=" + clientMediaAddress + "}";
    }
}
