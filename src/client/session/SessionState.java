package client.session;

/**
 * Client-side mirror of the control session lifecycle.
 */
public enum SessionState {
    DISCONNECTED,
    CONNECTED,
    JOINED,
    READY,
    PLAYING,
    CLOSED
}
