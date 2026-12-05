package common.protocol;

/**
 * Wire-level limits and server-push prefixes for the TCP control channel.
 */
public final class Protocol {

    /** Longest control line (excluding newline) either side will accept. */
    public static final int MAX_LINE_LENGTH = 4096;
    /** Longest TEXT/CHAT body. */
    public static final int MAX_MESSAGE_LENGTH = 1024;

    /** {@code MSG <timestamp> <text>} */
    public static final String PUSH_MSG = "MSG";
    /** {@code CHATMSG <timestamp> <chatId> <STREAMER|VIEWER> <text>} */
    public static final String PUSH_CHAT = "CHATMSG";
    public static final String PUSH_END = "END";

    /** {@code reason=} values carried by {@link #PUSH_END}. */
    public static final String END_STREAMER_LEFT = "STREAMER_LEFT";
    public static final String END_SERVER_SHUTDOWN = "SERVER_SHUTDOWN";

    private Protocol() {}

    /**
     * TEXT/CHAT bodies must be non-blank, bounded, and free of control
     * characters so they cannot break line framing or terminal output.
     */
    public static boolean isValidMessage(String text) {
        if (text == null || text.isBlank() || text.length() > MAX_MESSAGE_LENGTH) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (Character.isISOControl(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Short public name for a session in chat: the first 8 hex digits of its id.
     * Lets a client recognise its own messages.
     */
    public static String chatId(String sessionId) {
        String compact = sessionId.replace("-", "");
        return compact.length() <= 8 ? compact : compact.substring(0, 8);
    }

    public static boolean isPush(String line, String prefix) {
        return line.equals(prefix) || line.startsWith(prefix + " ");
    }
}
