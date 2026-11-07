package stream.session;

import java.net.SocketAddress;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Per-client session bookkeeping: state + peer media address.
 * Media payload / packet sequencing will plug in later.
 */
public final class StreamSession {

    private final String sessionId;
    private final AtomicReference<SessionState> state =
            new AtomicReference<>(SessionState.INIT);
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

    public SocketAddress clientMediaAddress() {
        return clientMediaAddress;
    }

    public int clientMediaPort() {
        return clientMediaPort;
    }

    /**
     * Transition INIT → READY after the client has negotiated a media port.
     */
    public boolean setup(SocketAddress mediaAddress, int mediaPort) {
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
                + ", state=" + state.get()
                + ", mediaPort=" + clientMediaPort + "}";
    }
}
