package stream.session;

/**
 * High-level lifecycle of a client control session.
 * Mirrors typical RTSP-style states without implementing the protocol yet.
 */
public enum SessionState {
    INIT,
    READY,
    PLAYING,
    CLOSED
}
