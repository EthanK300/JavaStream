package media;

import java.nio.ByteBuffer;
import java.util.UUID;

/** 10 ms of 48 kHz mono, signed 16-bit little-endian PCM per UDP payload. */
public record AudioPacket(UUID clip, long sampleOffset, byte[] pcm) {
    public static final int SAMPLE_RATE = 48000;
    public static final int SAMPLES = 480;
    public static final int BYTES_PER_SAMPLE = 2;
    public static final int MAX_PCM = SAMPLES * BYTES_PER_SAMPLE;
    private static final int HEADER = 32;
    private static final int MAGIC = 0x4A534131; // JSA1

    public byte[] encode() {
        if (sampleOffset < 0 || pcm.length == 0 || pcm.length > MAX_PCM
                || pcm.length % BYTES_PER_SAMPLE != 0) {
            throw new IllegalArgumentException("invalid audio packet");
        }
        return ByteBuffer.allocate(HEADER + pcm.length).putInt(MAGIC)
                .putLong(clip.getMostSignificantBits()).putLong(clip.getLeastSignificantBits())
                .putLong(sampleOffset).putInt(pcm.length).put(pcm).array();
    }

    public static AudioPacket decode(byte[] payload) {
        if (payload.length < HEADER || payload.length > HEADER + MAX_PCM) {
            return null;
        }
        ByteBuffer bytes = ByteBuffer.wrap(payload);
        if (bytes.getInt() != MAGIC) {
            return null;
        }
        UUID clip = new UUID(bytes.getLong(), bytes.getLong());
        long offset = bytes.getLong();
        int size = bytes.getInt();
        if (offset < 0 || offset > Long.MAX_VALUE / 1_000_000L
                || size < 1 || size % BYTES_PER_SAMPLE != 0 || size != bytes.remaining()) {
            return null;
        }
        byte[] pcm = new byte[size];
        bytes.get(pcm);
        return new AudioPacket(clip, offset, pcm);
    }
}
