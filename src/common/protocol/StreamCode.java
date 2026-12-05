package common.protocol;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.Optional;

/**
 * Join codes shared by streamers and viewers: 4-16 ASCII letters/digits,
 * case-insensitive on input and always uppercase on the wire.
 */
public final class StreamCode {

    public static final int MIN_LENGTH = 4;
    public static final int MAX_LENGTH = 16;
    public static final int GENERATED_LENGTH = 6;

    private static final String GENERATED_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private StreamCode() {}

    public static String normalize(String raw) {
        return raw == null ? null : raw.trim().toUpperCase(Locale.ROOT);
    }

    public static boolean isValid(String code) {
        if (code == null || code.length() < MIN_LENGTH || code.length() > MAX_LENGTH) {
            return false;
        }
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** Normalizes and validates; empty if the input is not a legal code. */
    public static Optional<String> parse(String raw) {
        String code = normalize(raw);
        return isValid(code) ? Optional.of(code) : Optional.empty();
    }

    public static String generate() {
        StringBuilder sb = new StringBuilder(GENERATED_LENGTH);
        for (int i = 0; i < GENERATED_LENGTH; i++) {
            sb.append(GENERATED_ALPHABET.charAt(RANDOM.nextInt(GENERATED_ALPHABET.length())));
        }
        return sb.toString();
    }

    public static String describeRule() {
        return MIN_LENGTH + "-" + MAX_LENGTH + " letters/digits";
    }
}
