package stream.protocol;

/**
 * Named control verbs the server understands on the TCP channel.
 * Parsing of full protocol messages (headers, CSeq, etc.) comes later.
 */
public enum ControlCommand {
    SETUP,
    PLAY,
    PAUSE,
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
