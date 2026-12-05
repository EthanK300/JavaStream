package common.protocol;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

/**
 * UDP media datagram carrying one chunk of an encoded video frame.
 * Layout (big-endian):
 * <pre>
 *   u16  magic        0x4A53 ("JS")
 *   u8   version      2
 *   u8   codeLen      StreamCode.MIN_LENGTH..MAX_LENGTH
 *   u8[] code         ASCII room code (server routes and authorizes on this)
 *   u32  frame        per-streamer frame number, increasing
 *   u16  index        chunk index within the frame
 *   u32  frameLength  total encoded frame size in bytes
 *   u8[] chunk        bytes [index * MAX_CHUNK, ...) of the frame
 * </pre>
 * Header is 18-30 bytes, so a full datagram stays under 1200 bytes.
 */
public final class MediaPacket {

    public static final short MAGIC = 0x4A53;
    public static final byte VERSION = 2;
    public static final int MAX_CHUNK = 1160;
    public static final int MAX_FRAME = 1024 * 1024;
    public static final int MAX_DATAGRAM = 65507;

    private static final int FIXED_HEADER = 2 + 1 + 1 + 4 + 2 + 4;

    private final String code;
    private final int frame;
    private final int index;
    private final int frameLength;
    private final byte[] chunk;

    public MediaPacket(String code, int frame, int index, int frameLength, byte[] chunk) {
        if (!StreamCode.isValid(code)) {
            throw new IllegalArgumentException("invalid stream code");
        }
        Objects.requireNonNull(chunk, "chunk");
        if (!isConsistent(frameLength, index, chunk.length)) {
            throw new IllegalArgumentException("chunk does not fit frame layout");
        }
        this.code = code;
        this.frame = frame;
        this.index = index;
        this.frameLength = frameLength;
        this.chunk = chunk;
    }

    /** Builds chunk {@code index} of {@code data}. */
    public static MediaPacket ofFrameChunk(String code, int frame, byte[] data, int index) {
        int offset = index * MAX_CHUNK;
        int size = chunkSize(data.length, index);
        return new MediaPacket(code, frame, index, data.length,
                Arrays.copyOfRange(data, offset, offset + size));
    }

    public static int chunkCount(int frameLength) {
        return (frameLength + MAX_CHUNK - 1) / MAX_CHUNK;
    }

    public static int chunkSize(int frameLength, int index) {
        return Math.min(MAX_CHUNK, frameLength - index * MAX_CHUNK);
    }

    public String code() {
        return code;
    }

    public int frame() {
        return frame;
    }

    public int index() {
        return index;
    }

    public int frameLength() {
        return frameLength;
    }

    public byte[] chunk() {
        return chunk;
    }

    public byte[] encode() {
        byte[] codeBytes = code.getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(FIXED_HEADER + codeBytes.length + chunk.length)
                .putShort(MAGIC)
                .put(VERSION)
                .put((byte) codeBytes.length)
                .put(codeBytes)
                .putInt(frame)
                .putShort((short) index)
                .putInt(frameLength)
                .put(chunk)
                .array();
    }

    /** Validates the whole datagram and returns just the room code, without copying the chunk. */
    public static Optional<String> readCode(byte[] data, int offset, int length) {
        ByteBuffer buf = ByteBuffer.wrap(data, offset, length);
        Optional<String> code = readHeaderCode(buf);
        if (code.isEmpty() || !readLayout(buf)) {
            return Optional.empty();
        }
        return code;
    }

    public static Optional<MediaPacket> decode(byte[] data, int offset, int length) {
        ByteBuffer buf = ByteBuffer.wrap(data, offset, length);
        Optional<String> code = readHeaderCode(buf);
        if (code.isEmpty()) {
            return Optional.empty();
        }
        int start = buf.position();
        if (!readLayout(buf)) {
            return Optional.empty();
        }
        buf.position(start);
        int frame = buf.getInt();
        int index = buf.getShort() & 0xFFFF;
        int frameLength = buf.getInt();
        byte[] chunk = new byte[buf.remaining()];
        buf.get(chunk);
        return Optional.of(new MediaPacket(code.get(), frame, index, frameLength, chunk));
    }

    private static boolean isConsistent(int frameLength, int index, int chunkLength) {
        return frameLength >= 1 && frameLength <= MAX_FRAME
                && index >= 0 && index < chunkCount(frameLength)
                && chunkLength == chunkSize(frameLength, index);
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
            return StreamCode.isValid(code) ? Optional.of(code) : Optional.empty();
        } catch (BufferUnderflowException ex) {
            return Optional.empty();
        }
    }

    /** Consumes frame/index/length and checks the remaining bytes match the chunk they claim. */
    private static boolean readLayout(ByteBuffer buf) {
        if (buf.remaining() < 4 + 2 + 4) {
            return false;
        }
        buf.getInt();
        int index = buf.getShort() & 0xFFFF;
        int frameLength = buf.getInt();
        return isConsistent(frameLength, index, buf.remaining());
    }
}
