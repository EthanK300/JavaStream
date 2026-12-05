package common.protocol;

import java.util.UUID;
import java.util.Objects;

/** 10 ms of 48 kHz mono, signed 16-bit little-endian PCM per UDP payload. */
public record AudioPacket(UUID clip, long sampleOffset, byte[] pcm) {
    public static final int SAMPLE_RATE = 48000;
    public static final int SAMPLES = 480;
    public static final int BYTES_PER_SAMPLE = 2;
    public static final int MAX_PCM = SAMPLES * BYTES_PER_SAMPLE;
    public AudioPacket {
        Objects.requireNonNull(clip, "clip");
        Objects.requireNonNull(pcm, "pcm");
        if (sampleOffset < 0 || sampleOffset > Long.MAX_VALUE / 1_000_000L
                || pcm.length == 0 || pcm.length > MAX_PCM
                || pcm.length % BYTES_PER_SAMPLE != 0) {
            throw new IllegalArgumentException("invalid audio packet");
        }
    }
}
