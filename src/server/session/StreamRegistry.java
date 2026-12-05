package server.session;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Maps join codes to active stream rooms.
 * Streamers register a code; viewers look one up.
 */
public final class StreamRegistry {

    private static final int MIN_CODE_LEN = 4;
    private static final int MAX_CODE_LEN = 16;

    private final ConcurrentMap<String, StreamRoom> rooms = new ConcurrentHashMap<>();

    public static String normalizeCode(String raw) {
        if (raw == null) {
            return null;
        }
        return raw.trim().toUpperCase(Locale.ROOT);
    }

    public static boolean isValidCode(String code) {
        if (code == null || code.length() < MIN_CODE_LEN || code.length() > MAX_CODE_LEN) {
            return false;
        }
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (!Character.isLetterOrDigit(c)) {
                return false;
            }
        }
        return true;
    }

    public boolean isCodeTaken(String rawCode) {
        String code = normalizeCode(rawCode);
        if (code == null) {
            return false;
        }
        StreamRoom room = rooms.get(code);
        return room != null && room.isOpen();
    }

    /**
     * Creates a room for {@code streamer} under {@code code}.
     * @return empty if the code is invalid or already taken
     */
    public Optional<StreamRoom> createRoom(String rawCode, StreamSession streamer) {
        Objects.requireNonNull(streamer, "streamer");
        String code = normalizeCode(rawCode);
        if (!isValidCode(code)) {
            return Optional.empty();
        }
        StreamRoom room = new StreamRoom(code, streamer);
        if (rooms.putIfAbsent(code, room) != null) {
            return Optional.empty();
        }
        return Optional.of(room);
    }

    public Optional<StreamRoom> findOpenRoom(String rawCode) {
        String code = normalizeCode(rawCode);
        if (code == null) {
            return Optional.empty();
        }
        StreamRoom room = rooms.get(code);
        if (room == null || !room.isOpen()) {
            return Optional.empty();
        }
        return Optional.of(room);
    }

    public void removeRoom(String rawCode) {
        String code = normalizeCode(rawCode);
        if (code == null) {
            return;
        }
        StreamRoom room = rooms.remove(code);
        if (room != null) {
            room.close();
        }
    }

    public Optional<StreamRoom> findStreamer(String sessionId) {
        return rooms.values().stream()
                .filter(room -> room.isOpen() && room.streamer().sessionId().equals(sessionId))
                .findFirst();
    }
}
