package server.session;

import java.net.SocketAddress;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Per-client session bookkeeping: role, stream code, state, media address.
 */
public final class StreamSession {

    private final String sessionId;
    private final AtomicReference<SessionState> state =
            new AtomicReference<>(SessionState.INIT);
    private volatile ClientRole role = ClientRole.NONE;
    private volatile String streamCode;
    private volatile SocketAddress clientMediaAddress;
    private volatile int clientMediaPort = -1;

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

    public SocketAddress clientMediaAddress() {
        return clientMediaAddress;
    }

    public int clientMediaPort() {
        return clientMediaPort;
    }

    /**
     * Claim a role and join code while still in INIT.
     */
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

    public boolean setup(SocketAddress mediaAddress, int mediaPort) {
        if (role == ClientRole.NONE) {
            return false;
        }
        this.clientMediaAddress = mediaAddress;
        this.clientMediaPort = mediaPort;
        return state.compareAndSet(SessionState.INIT, SessionState.READY);
    }

    public boolean play() {
        return state.compareAndSet(SessionState.READY, SessionState.PLAYING)
                || state.get() == SessionState.PLAYING;
    }

    public boolean pause() {
        return state.compareAndSet(SessionState.PLAYING, SessionState.READY);
    }

    public void close() {
        state.set(SessionState.CLOSED);
        clientMediaAddress = null;
        clientMediaPort = -1;
    }

    @Override
    public String toString() {
        return "StreamSession{id=" + sessionId
                + ", role=" + role
                + ", code=" + streamCode
                + ", state=" + state.get()
                + ", mediaPort=" + clientMediaPort + "}";
    }
}
