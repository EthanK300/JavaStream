package server.session;

import common.protocol.StreamCode;

import java.net.InetSocketAddress;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Maps join codes to active stream rooms, and streamer UDP source addresses
 * to the room they are allowed to publish into.
 */
public final class StreamRegistry {

    private final int maxViewersPerRoom;
    private final ConcurrentMap<String, StreamRoom> rooms = new ConcurrentHashMap<>();
    private final ConcurrentMap<InetSocketAddress, StreamRoom> streamerMedia =
            new ConcurrentHashMap<>();

    public StreamRegistry(int maxViewersPerRoom) {
        this.maxViewersPerRoom = maxViewersPerRoom;
    }

    /**
     * Creates a room for {@code streamer} under an already-validated {@code code}.
     * @return empty if the code is invalid or already taken
     */
    public Optional<StreamRoom> createRoom(String code, StreamSession streamer) {
        Objects.requireNonNull(streamer, "streamer");
        if (!StreamCode.isValid(code)) {
            return Optional.empty();
        }
        StreamRoom room = new StreamRoom(code, streamer, maxViewersPerRoom);
        if (rooms.putIfAbsent(code, room) != null) {
            return Optional.empty();
        }
        return Optional.of(room);
    }

    public Optional<StreamRoom> findOpenRoom(String code) {
        if (code == null) {
            return Optional.empty();
        }
        StreamRoom room = rooms.get(code);
        if (room == null || !room.isOpen()) {
            return Optional.empty();
        }
        return Optional.of(room);
    }

    /**
     * Registers {@code source} as the only UDP address allowed to publish into
     * {@code room}, replacing any address the room previously used.
     * @return false if another room already owns {@code source} or the room is closed
     */
    public boolean bindStreamerMedia(StreamRoom room, InetSocketAddress source) {
        Objects.requireNonNull(room, "room");
        Objects.requireNonNull(source, "source");
        StreamRoom owner = streamerMedia.putIfAbsent(source, room);
        if (owner != null && owner != room) {
            return false;
        }
        streamerMedia.entrySet().removeIf(e -> e.getValue() == room && !e.getKey().equals(source));
        if (!room.isOpen()) {
            streamerMedia.remove(source, room);
            return false;
        }
        return true;
    }

    /**
     * Resolves the room a media datagram belongs to. Both the UDP source
     * address and the room code in the packet must match the streamer's
     * registration; either alone is not enough.
     */
    public Optional<StreamRoom> findMediaRoom(InetSocketAddress source, String code) {
        StreamRoom bySource = streamerMedia.get(source);
        if (bySource == null || !bySource.isOpen() || !bySource.code().equals(code)) {
            return Optional.empty();
        }
        if (rooms.get(code) != bySource) {
            return Optional.empty();
        }
        return Optional.of(bySource);
    }

    /** Unregisters and closes {@code room}, which notifies its viewers. */
    public void removeRoom(StreamRoom room) {
        Objects.requireNonNull(room, "room");
        rooms.remove(room.code(), room);
        streamerMedia.values().removeIf(r -> r == room);
        room.close();
    }
}
