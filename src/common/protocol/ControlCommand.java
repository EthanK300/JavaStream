package common.protocol;

import java.util.Locale;

/**
 * Control verbs on the TCP channel, shared by client and server.
 */
public enum ControlCommand {
    STREAM(true),
    WATCH(true),
    SETUP(true),
    PLAY(false),
    PAUSE(false),
    TEXT(true),
    CHAT(true),
    TEARDOWN(false),
    UNKNOWN(false);

    private final boolean requiresArgument;

    ControlCommand(boolean requiresArgument) {
        this.requiresArgument = requiresArgument;
    }

    public boolean requiresArgument() {
        return requiresArgument;
    }

    public static ControlCommand fromToken(String token) {
        if (token == null || token.isBlank()) {
            return UNKNOWN;
        }
        try {
            return ControlCommand.valueOf(token.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return UNKNOWN;
        }
    }
}
