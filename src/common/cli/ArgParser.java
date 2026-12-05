package common.cli;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Strict command-line parser shared by server and client.
 * Accepts {@code --name value}, {@code --name=value}, boolean flags, and
 * positionals. Unknown or repeated options are rejected rather than guessed at.
 */
public final class ArgParser {

    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9.:\\-]{1,253}");

    private final Map<String, String> values;
    private final Set<String> flags;
    private final List<String> positionals;

    private ArgParser(Map<String, String> values, Set<String> flags, List<String> positionals) {
        this.values = values;
        this.flags = flags;
        this.positionals = positionals;
    }

    /**
     * @param valueOptions option names (without {@code --}) that take a value
     * @param flagOptions option names that are boolean switches
     * @param maxPositionals how many bare arguments are allowed
     */
    public static ArgParser parse(
            String[] args,
            Set<String> valueOptions,
            Set<String> flagOptions,
            int maxPositionals) {
        Map<String, String> values = new HashMap<>();
        Set<String> flags = new HashSet<>();
        List<String> positionals = new ArrayList<>();

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("-h")) {
                arg = "--help";
            }
            if (!arg.startsWith("--")) {
                if (positionals.size() >= maxPositionals) {
                    throw new IllegalArgumentException("unexpected argument: " + arg);
                }
                positionals.add(arg);
                continue;
            }

            String body = arg.substring(2);
            String name = body;
            String inline = null;
            int eq = body.indexOf('=');
            if (eq >= 0) {
                name = body.substring(0, eq);
                inline = body.substring(eq + 1);
            }

            if (flagOptions.contains(name)) {
                if (inline != null) {
                    throw new IllegalArgumentException("--" + name + " does not take a value");
                }
                flags.add(name);
            } else if (valueOptions.contains(name)) {
                String value = inline;
                if (value == null) {
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException("--" + name + " requires a value");
                    }
                    value = args[++i];
                }
                if (values.putIfAbsent(name, value) != null) {
                    throw new IllegalArgumentException("--" + name + " given more than once");
                }
            } else {
                throw new IllegalArgumentException("unknown option: --" + name);
            }
        }
        return new ArgParser(values, flags, Collections.unmodifiableList(positionals));
    }

    public boolean flag(String name) {
        return flags.contains(name);
    }

    public Optional<String> value(String name) {
        return Optional.ofNullable(values.get(name));
    }

    public Optional<String> positional(int index) {
        return index < positionals.size() ? Optional.of(positionals.get(index)) : Optional.empty();
    }

    public int intValue(String name, int defaultValue, int min, int max) {
        Optional<String> raw = value(name);
        return raw.isEmpty() ? defaultValue : parseInt("--" + name, raw.get(), min, max);
    }

    /** Port option: 1-65535, or 0 too when {@code allowEphemeral}. */
    public int port(String name, int defaultValue, boolean allowEphemeral) {
        return intValue(name, defaultValue, allowEphemeral ? 0 : 1, 65535);
    }

    public String host(String name, String defaultValue) {
        Optional<String> raw = value(name);
        return raw.isEmpty() ? defaultValue : parseHost("--" + name, raw.get());
    }

    /** Hostname or IP literal: letters, digits, '.', ':' and '-' only. */
    public static String parseHost(String label, String raw) {
        String host = raw.trim();
        if (!HOST.matcher(host).matches()) {
            throw new IllegalArgumentException(label + " is not a valid host: " + raw);
        }
        return host;
    }

    public static int parseInt(String label, String raw, int min, int max) {
        int value;
        try {
            value = Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(label + " must be an integer: " + raw);
        }
        if (value < min || value > max) {
            throw new IllegalArgumentException(label + " must be in " + min + ".." + max + ": " + value);
        }
        return value;
    }
}
