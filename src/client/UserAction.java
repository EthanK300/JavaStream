package client;

import client.session.ClientRole;

import java.util.Locale;

/**
 * Something the user asked for, from either the window or the terminal.
 * Actions are queued and run on one worker thread, because control-channel
 * calls block waiting for the server and must not run on the Swing thread.
 * Local actions (audio settings) never touch the server and run immediately.
 */
public record UserAction(Kind kind, String argument) {

    public enum Kind {
        PLAY, PAUSE, VIDEO, SCREEN, STOP_SCREEN, TEXT, CHAT, STATS, QUIT,
        /** Argument "on" or "off". */
        MUTE,
        /** Argument is a percentage, 0-100. Viewers only. */
        VOLUME;

        public boolean isLocal() {
            return this == MUTE || this == VOLUME;
        }
    }

    public static UserAction of(Kind kind) {
        return new UserAction(kind, null);
    }

    public static UserAction of(Kind kind, String argument) {
        return new UserAction(kind, argument);
    }

    /**
     * Parses a terminal line. Unrecognised lines are room chat.
     * @return null for a blank line
     */
    public static UserAction parse(String line, ClientRole role) {
        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        int space = trimmed.indexOf(' ');
        String cmd = (space < 0 ? trimmed : trimmed.substring(0, space)).toLowerCase(Locale.ROOT);
        String rest = space < 0 ? "" : trimmed.substring(space + 1).trim();
        boolean streamer = role == ClientRole.STREAMER;
        return switch (cmd) {
            case "play" -> of(Kind.PLAY);
            case "pause" -> of(Kind.PAUSE);
            case "stats" -> of(Kind.STATS);
            case "quit", "exit", "teardown" -> of(Kind.QUIT);
            case "chat" -> of(Kind.CHAT, rest);
            case "video" -> streamer ? of(Kind.VIDEO, unquote(rest)) : of(Kind.CHAT, trimmed);
            case "screen" -> streamer ? of(Kind.SCREEN) : of(Kind.CHAT, trimmed);
            case "stopscreen" -> streamer ? of(Kind.STOP_SCREEN) : of(Kind.CHAT, trimmed);
            case "text" -> streamer ? of(Kind.TEXT, rest) : of(Kind.CHAT, trimmed);
            case "mute" -> rest.isEmpty() ? of(Kind.MUTE, "on") : of(Kind.CHAT, trimmed);
            case "unmute" -> rest.isEmpty() ? of(Kind.MUTE, "off") : of(Kind.CHAT, trimmed);
            case "volume" -> streamer ? of(Kind.CHAT, trimmed) : of(Kind.VOLUME, rest);
            default -> of(Kind.CHAT, trimmed);
        };
    }

    private static String unquote(String path) {
        if (path.length() >= 2 && path.startsWith("\"") && path.endsWith("\"")) {
            return path.substring(1, path.length() - 1);
        }
        return path;
    }
}
