package client.protocol;

/**
 * Control verbs the client can send on the TCP channel.
 */
public enum ControlCommand {
    STREAM,
    WATCH,
    SETUP,
    PLAY,
    PAUSE,
    TEXT,
    CHAT,
    TEARDOWN
}
