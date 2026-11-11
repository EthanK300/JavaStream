package server.session;

/**
 * High-level lifecycle of a client control session.
 */
public enum SessionState {
    INIT,
    READY,
    PLAYING,
    CLOSED
}
