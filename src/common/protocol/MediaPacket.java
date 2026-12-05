package common.protocol;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * UDP media datagram carrying video or PCM audio.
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
 * Version 3 adds a type byte (0 video, 1 audio), a 16-byte clip UUID and an
 * 8-byte position after frameLength. Position is microseconds for video and
 * a sample offset for audio. Its chunks are at most MAX_TIMED_CHUNK bytes.
 * Version 2 video packets remain supported.
 */
public final class MediaPacket {

    public static final short MAGIC = 0x4A53;
    public static final byte VERSION = 2;
    public static final byte TIMED_VERSION = 3;
    public static final int MAX_CHUNK = 1160;
    public static final int MAX_TIMED_CHUNK = 1120;
    public static final int MAX_FRAME = 1024 * 1024;
    public static final int MAX_DATAGRAM = 65507;

    private static final int FIXED_HEADER = 2 + 1 + 1 + 4 + 2 + 4;

    private final String code;
    private final int frame;
    private final int index;
    private final int frameLength;
    private final byte[] chunk;
    private final UUID clip;
    private final long position;
    private final boolean audio;

    public MediaPacket(String code, int frame, int index, int frameLength, byte[] chunk) {
        this(code, frame, index, frameLength, chunk, null, -1, false);
    }

    private MediaPacket(String code, int frame, int index, int frameLength, byte[] chunk,
            UUID clip, long position, boolean audio) {
        if (!StreamCode.isValid(code)) {
            throw new IllegalArgumentException("invalid stream code");
        }
        Objects.requireNonNull(chunk, "chunk");
        int capacity = clip == null ? MAX_CHUNK : MAX_TIMED_CHUNK;
        if (!isConsistent(frameLength, index, chunk.length, capacity)
                || (clip != null && (position < 0 || position > Long.MAX_VALUE / 1_000_000L))
                || (audio && (index != 0 || frameLength > AudioPacket.MAX_PCM
                        || frameLength % AudioPacket.BYTES_PER_SAMPLE != 0))) {
            throw new IllegalArgumentException("chunk does not fit frame layout");
        }
        this.code = code;
        this.frame = frame;
        this.index = index;
        this.frameLength = frameLength;
        this.chunk = chunk;
        this.clip = clip;
        this.position = position;
        this.audio = audio;
    }

    /** Builds chunk {@code index} of {@code data}. */
    public static MediaPacket ofFrameChunk(String code, int frame, byte[] data, int index) {
        int offset = index * MAX_CHUNK;
        int size = chunkSize(data.length, index);
        return new MediaPacket(code, frame, index, data.length,
                Arrays.copyOfRange(data, offset, offset + size));
    }

    public static MediaPacket ofTimedFrameChunk(String code, int frame, UUID clip,
            long micros, byte[] data, int index) {
        Objects.requireNonNull(clip, "clip");
        int offset = index * MAX_TIMED_CHUNK;
        int size = Math.min(MAX_TIMED_CHUNK, data.length - offset);
        return new MediaPacket(code, frame, index, data.length,
                Arrays.copyOfRange(data, offset, offset + size), clip, micros, false);
    }

    public static MediaPacket ofAudio(String code, int frame, AudioPacket audio) {
        return new MediaPacket(code, frame, 0, audio.pcm().length, audio.pcm(),
                Objects.requireNonNull(audio.clip(), "clip"), audio.sampleOffset(), true);
    }

    public UUID clip() { return clip; }

    public long position() { return position; }

    public boolean isAudio() { return audio; }

    public int chunkCapacity() { return clip == null ? MAX_CHUNK : MAX_TIMED_CHUNK; }

    public int chunksInFrame() { return (frameLength + chunkCapacity() - 1) / chunkCapacity(); }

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
        ByteBuffer bytes = ByteBuffer.allocate(FIXED_HEADER + codeBytes.length + chunk.length
                + (clip == null ? 0 : 25))
                .putShort(MAGIC)
                .put(clip == null ? VERSION : TIMED_VERSION)
                .put((byte) codeBytes.length)
                .put(codeBytes)
                .putInt(frame)
                .putShort((short) index)
                .putInt(frameLength);
        if (clip != null) {
            bytes.put((byte) (audio ? 1 : 0)).putLong(clip.getMostSignificantBits())
                    .putLong(clip.getLeastSignificantBits()).putLong(position);
        }
        return bytes.put(chunk).array();
    }

    /** Validates the whole datagram and returns just the room code, without copying the chunk. */
    public static Optional<String> readCode(byte[] data, int offset, int length) {
        ByteBuffer buf = ByteBuffer.wrap(data, offset, length);
        Optional<String> code = readHeaderCode(buf);
        if (code.isEmpty() || !readLayout(buf, data[offset + 2])) {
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
        byte version = data[offset + 2];
        if (!readLayout(buf, version)) {
            return Optional.empty();
        }
        buf.position(start);
        int frame = buf.getInt();
        int index = buf.getShort() & 0xFFFF;
        int frameLength = buf.getInt();
        UUID clip = null;
        long position = -1;
        boolean audio = false;
        if (version == TIMED_VERSION) {
            audio = buf.get() == 1;
            clip = new UUID(buf.getLong(), buf.getLong());
            position = buf.getLong();
        }
        byte[] chunk = new byte[buf.remaining()];
        buf.get(chunk);
        return Optional.of(new MediaPacket(code.get(), frame, index, frameLength, chunk,
                clip, position, audio));
    }

    private static boolean isConsistent(int frameLength, int index, int chunkLength, int capacity) {
        return frameLength >= 1 && frameLength <= MAX_FRAME
                && index >= 0 && index < (frameLength + capacity - 1) / capacity
                && chunkLength == Math.min(capacity, frameLength - index * capacity);
    }

    private static Optional<String> readHeaderCode(ByteBuffer buf) {
        try {
            if (buf.remaining() < FIXED_HEADER + StreamCode.MIN_LENGTH) {
                return Optional.empty();
            }
            if (buf.getShort() != MAGIC) {
                return Optional.empty();
            }
            byte version = buf.get();
            if (version != VERSION && version != TIMED_VERSION) {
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
    private static boolean readLayout(ByteBuffer buf, byte version) {
        if (buf.remaining() < 10 + (version == TIMED_VERSION ? 25 : 0)) {
            return false;
        }
        buf.getInt();
        int index = buf.getShort() & 0xFFFF;
        int frameLength = buf.getInt();
        int capacity = MAX_CHUNK;
        if (version == TIMED_VERSION) {
            int type = buf.get();
            buf.getLong();
            buf.getLong();
            long position = buf.getLong();
            if (type < 0 || type > 1 || position < 0 || position > Long.MAX_VALUE / 1_000_000L
                    || (type == 1 && (index != 0 || frameLength > AudioPacket.MAX_PCM
                            || frameLength % AudioPacket.BYTES_PER_SAMPLE != 0))) {
                return false;
            }
            capacity = MAX_TIMED_CHUNK;
        }
        return isConsistent(frameLength, index, buf.remaining(), capacity);
    }
}
