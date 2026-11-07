package stream.protocol;

import java.util.Objects;

/**
 * Minimal parsed control line: command + optional argument.
 * Example wire forms (temporary, not a real protocol):
 *   SETUP 5006
 *   PLAY
 *   PAUSE
 *   TEARDOWN
 */
public final class ControlMessage {

    private final ControlCommand command;
    private final String argument;

    public ControlMessage(ControlCommand command, String argument) {
        this.command = Objects.requireNonNull(command, "command");
        this.argument = argument;
    }

    public ControlCommand command() {
        return command;
    }

    public String argument() {
        return argument;
    }

    public static ControlMessage parseLine(String line) {
        if (line == null || line.isBlank()) {
            return new ControlMessage(ControlCommand.UNKNOWN, null);
        }
        String trimmed = line.trim();
        int space = trimmed.indexOf(' ');
        if (space < 0) {
            return new ControlMessage(ControlCommand.fromToken(trimmed), null);
        }
        String cmd = trimmed.substring(0, space);
        String arg = trimmed.substring(space + 1).trim();
        return new ControlMessage(
                ControlCommand.fromToken(cmd),
                arg.isEmpty() ? null : arg);
    }

    @Override
    public String toString() {
        return argument == null
                ? command.name()
                : command.name() + " " + argument;
    }
}
