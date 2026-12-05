package media;

import java.net.DatagramPacket;
import java.nio.ByteBuffer;
import java.util.UUID;

/**
 * Versioned header followed by up to 1160 JPEG bytes.
 * JSV1 uses a frame number. JSV2 uses a per-clip UUID and clip time in microseconds.
 */
public record VideoPacket(UUID sender, long frame, int index, int length, byte[] payload,
        boolean timed) {
    public static final int MAX_PACKET = 1200;
    public static final int HEADER = 40;
    public static final int CHUNK = MAX_PACKET - HEADER;
    public static final int MAX_FRAME = 1024 * 1024;
    private static final int MAGIC = 0x4A535631; // JSV1
    private static final int TIMED_MAGIC = 0x4A535632; // JSV2: frame is clip time in microseconds

    public static byte[] encode(UUID sender, long frame, byte[] jpeg, int index) {
        return encode(sender, frame, jpeg, index, MAGIC);
    }

    public static byte[] encodeTimed(UUID clip, long presentationMicros, byte[] jpeg, int index) {
        return encode(clip, presentationMicros, jpeg, index, TIMED_MAGIC);
    }

    private static byte[] encode(UUID sender, long frame, byte[] jpeg, int index, int magic) {
        int offset = index * CHUNK;
        int size = Math.min(CHUNK, jpeg.length - offset);
        return ByteBuffer.allocate(HEADER + size).putInt(magic)
                .putLong(sender.getMostSignificantBits()).putLong(sender.getLeastSignificantBits())
                .putLong(frame).putInt(index).putInt(jpeg.length).putInt(size)
                .put(jpeg, offset, size).array();
    }

    public static VideoPacket decode(DatagramPacket packet) {
        if (packet.getLength() < HEADER || packet.getLength() > MAX_PACKET) {
            return null;
        }
        ByteBuffer bytes = ByteBuffer.wrap(packet.getData(), packet.getOffset(), packet.getLength());
        int magic = bytes.getInt();
        if (magic != MAGIC && magic != TIMED_MAGIC) {
            return null;
        }
        UUID sender = new UUID(bytes.getLong(), bytes.getLong());
        long frame = bytes.getLong();
        int index = bytes.getInt();
        int length = bytes.getInt();
        int size = bytes.getInt();
        if (frame < 0 || length < 1 || length > MAX_FRAME || index < 0
                || index >= (length + CHUNK - 1) / CHUNK
                || size != Math.min(CHUNK, length - index * CHUNK) || size != bytes.remaining()) {
            return null;
        }
        byte[] payload = new byte[size];
        bytes.get(payload);
        return new VideoPacket(sender, frame, index, length, payload, magic == TIMED_MAGIC);
    }
}
