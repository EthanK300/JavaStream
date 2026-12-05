package common.protocol;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;

/**
 * UDP media datagram. Layout (big-endian):
 * <pre>
 *   u16  magic      0x4A53 ("JS")
 *   u8   version    1
 *   u8   codeLen    StreamCode.MIN_LENGTH..MAX_LENGTH
 *   u8[] code       ASCII room code
 *   u32  sequence
 *   u64  timestampMs
 *   u8[] payload    remainder, at most MAX_PAYLOAD bytes
 * </pre>
 */
public final class MediaPacket {

    public static final short MAGIC = 0x4A53;
    public static final byte VERSION = 1;
    public static final int MAX_PAYLOAD = 1400;
    public static final int MAX_DATAGRAM = 65507;

    private static final int FIXED_HEADER = 2 + 1 + 1 + 4 + 8;

    private final String code;
    private final int sequence;
    private final long timestampMs;
    private final byte[] payload;

    public MediaPacket(String code, int sequence, long timestampMs, byte[] payload) {
        if (!StreamCode.isValid(code)) {
            throw new IllegalArgumentException("invalid stream code");
        }
        Objects.requireNonNull(payload, "payload");
        if (payload.length > MAX_PAYLOAD) {
            throw new IllegalArgumentException("payload exceeds " + MAX_PAYLOAD + " bytes");
        }
        this.code = code;
        this.sequence = sequence;
        this.timestampMs = timestampMs;
        this.payload = payload;
    }

    public String code() {
        return code;
    }

    public int sequence() {
        return sequence;
    }

    public long timestampMs() {
        return timestampMs;
    }

    public byte[] payload() {
        return payload;
    }

    public byte[] encode() {
        byte[] codeBytes = code.getBytes(StandardCharsets.US_ASCII);
        ByteBuffer buf = ByteBuffer.allocate(FIXED_HEADER + codeBytes.length + payload.length);
        buf.putShort(MAGIC);
        buf.put(VERSION);
        buf.put((byte) codeBytes.length);
        buf.put(codeBytes);
        buf.putInt(sequence);
        buf.putLong(timestampMs);
        buf.put(payload);
        return buf.array();
    }

    /** Validates the header and returns just the room code, without copying the payload. */
    public static Optional<String> readCode(byte[] data, int offset, int length) {
        ByteBuffer buf = ByteBuffer.wrap(data, offset, length);
        return readHeaderCode(buf);
    }

    public static Optional<MediaPacket> decode(byte[] data, int offset, int length) {
        ByteBuffer buf = ByteBuffer.wrap(data, offset, length);
        Optional<String> code = readHeaderCode(buf);
        if (code.isEmpty()) {
            return Optional.empty();
        }
        int sequence = buf.getInt();
        long timestampMs = buf.getLong();
        byte[] payload = new byte[buf.remaining()];
        buf.get(payload);
        return Optional.of(new MediaPacket(code.get(), sequence, timestampMs, payload));
    }

    private static Optional<String> readHeaderCode(ByteBuffer buf) {
        try {
            if (buf.remaining() < FIXED_HEADER + StreamCode.MIN_LENGTH) {
                return Optional.empty();
            }
            if (buf.getShort() != MAGIC || buf.get() != VERSION) {
                return Optional.empty();
            }
            int codeLen = buf.get() & 0xFF;
            if (codeLen < StreamCode.MIN_LENGTH || codeLen > StreamCode.MAX_LENGTH) {
                return Optional.empty();
            }
            byte[] codeBytes = new byte[codeLen];
            buf.get(codeBytes);
            String code = new String(codeBytes, StandardCharsets.US_ASCII);
            if (!StreamCode.isValid(code)) {
                return Optional.empty();
            }
            if (buf.remaining() < 4 + 8 || buf.remaining() - 12 > MAX_PAYLOAD) {
                return Optional.empty();
            }
            return Optional.of(code);
        } catch (BufferUnderflowException ex) {
            return Optional.empty();
        }
    }
}
