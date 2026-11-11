package server.protocol;

/**
 * Named control verbs the server understands on the TCP channel.
 */
public enum ControlCommand {
    STREAM,
    WATCH,
    SETUP,
    PLAY,
    PAUSE,
    TEXT,
    CHAT,
    TEARDOWN,
    UNKNOWN;

    public static ControlCommand fromToken(String token) {
        if (token == null || token.isBlank()) {
            return UNKNOWN;
        }
        try {
            return ControlCommand.valueOf(token.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return UNKNOWN;
        }
    }
}
