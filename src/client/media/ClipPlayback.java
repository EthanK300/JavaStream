package client.media;

import common.protocol.AudioPacket;
import common.protocol.MediaPacket;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;

/**
 * A bounded 100 ms playback buffer. The speaker sample position is the video
 * clock whenever audio is available. Silent clips use a local monotonic clock.
 */
public final class ClipPlayback implements AutoCloseable {
    private static final long BUFFER_NANOS = 100_000_000L;
    private static final AudioFormat FORMAT =
            new AudioFormat(AudioPacket.SAMPLE_RATE, 16, 1, true, false);
    private final Consumer<BufferedImage> display;
    private final FrameAssembler assembler = new FrameAssembler();
    private final TreeMap<Long, AudioPacket> audio = new TreeMap<>();
    private final TreeMap<Long, byte[]> video = new TreeMap<>();
    private final LinkedHashSet<UUID> retiredClips = new LinkedHashSet<>();
    private final ScheduledExecutorService worker;
    private SourceDataLine line;
    private UUID clip;
    private boolean playing;
    private boolean closed;
    private boolean deviceAttempted;
    private long readyAt;
    private long originMicros;
    private long originNanos;
    private long nextSample = -1;
    private long baseSample;
    private long baseLineFrame;
    private long lastAudioArrival;
    private long lastVideo = -1;
    private long generation;
    private volatile double gain = 1.0;

    public ClipPlayback(Consumer<BufferedImage> display) {
        this.display = display;
        worker = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "clip-playback");
            thread.setDaemon(true);
            return thread;
        });
        worker.scheduleAtFixedRate(this::tick, 0, 5, TimeUnit.MILLISECONDS);
    }

    /** Output volume: 0.0 silent, 1.0 unchanged. Takes effect within the 100 ms buffer. */
    public void setGain(double gain) {
        this.gain = Math.max(0.0, Math.min(1.0, gain));
    }

    public synchronized void setPlaying(boolean playing) {
        if (this.playing == playing) {
            return;
        }
        this.playing = playing;
        resetBuffer();
    }

    public synchronized void accept(AudioPacket packet) {
        if (!playing || closed || !selectClip(packet.clip())) {
            return;
        }
        if (nextSample >= 0 && packet.sampleOffset() < nextSample) {
            return;
        }
        initializeClock(packet.sampleOffset() * 1_000_000L / AudioPacket.SAMPLE_RATE);
        lastAudioArrival = System.nanoTime();
        audio.putIfAbsent(packet.sampleOffset(), packet);
        // At most half a second of PCM can be waiting in memory.
        while (audio.size() > 50) {
            audio.pollFirstEntry();
        }
    }

    public synchronized void accept(MediaPacket packet) {
        UUID incoming = packet.clip() == null ? new UUID(0, 0) : packet.clip();
        if (!playing || closed || !selectClip(incoming)) {
            return;
        }
        byte[] jpeg = assembler.accept(packet);
        if (jpeg == null) {
            return;
        }
        // Older senders have frame numbers rather than clip timestamps.
        long micros = packet.clip() != null ? packet.position()
                : Math.max(lastVideo + 1, readyAt == 0 ? 0
                        : originMicros + (System.nanoTime() - originNanos) / 1000);
        initializeClock(micros);
        video.put(micros, jpeg);
        // Include the sound device's own output latency as well as network jitter.
        while (video.size() > 16) {
            video.pollFirstEntry();
        }
    }

    private boolean selectClip(UUID incoming) {
        if (incoming.equals(clip)) {
            return true;
        }
        if (retiredClips.contains(incoming)) {
            return false;
        }
        if (clip != null) {
            retiredClips.add(clip);
            if (retiredClips.size() > 16) {
                retiredClips.remove(retiredClips.iterator().next());
            }
        }
        resetBuffer();
        clip = incoming;
        return true;
    }

    private void initializeClock(long micros) {
        if (readyAt == 0) {
            originMicros = micros;
            originNanos = System.nanoTime() + BUFFER_NANOS;
            readyAt = originNanos;
        }
    }

    private void resetBuffer() {
        generation++;
        audio.clear();
        video.clear();
        assembler.reset();
        readyAt = 0;
        nextSample = -1;
        lastVideo = -1;
        lastAudioArrival = 0;
        if (line != null) {
            line.stop();
            line.flush();
        }
    }

    private void tick() {
        if (shouldOpenAudio()) {
            openAudio();
        }
        byte[] jpeg;
        UUID frameClip;
        long frameGeneration;
        synchronized (this) {
            jpeg = advance();
            frameClip = clip;
            frameGeneration = generation;
        }
        if (jpeg == null) {
            return;
        }
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(jpeg));
            synchronized (this) {
                if (!closed && playing && frameGeneration == generation
                        && frameClip.equals(clip) && image != null) {
                    display.accept(image);
                }
            }
        } catch (IOException ex) {
            System.err.println("[video] invalid frame: " + ex.getMessage());
        }
    }

    private byte[] advance() {
        if (!playing || closed || readyAt == 0 || System.nanoTime() < readyAt) {
            return null;
        }
        playAudio();
        long position = originMicros + (System.nanoTime() - originNanos) / 1000;
        if (line != null && nextSample >= 0
                && System.nanoTime() - lastAudioArrival < 500_000_000L) {
            position = (baseSample + line.getLongFramePosition() - baseLineFrame)
                    * 1_000_000L / AudioPacket.SAMPLE_RATE;
            // Keep the fallback clock aligned if audio ends before the pictures.
            originMicros = position;
            originNanos = System.nanoTime();
        }
        var frame = video.floorEntry(position);
        if (frame != null && frame.getKey() > lastVideo) {
            lastVideo = frame.getKey();
            video.headMap(lastVideo, true).clear();
            return frame.getValue();
        }
        return null;
    }

    private synchronized boolean shouldOpenAudio() {
        if (!closed && playing && !audio.isEmpty() && !deviceAttempted) {
            deviceAttempted = true;
            return true;
        }
        return false;
    }

    private void openAudio() {
        SourceDataLine output = null;
        try {
            output = AudioSystem.getSourceDataLine(FORMAT);
            output.open(FORMAT, AudioPacket.MAX_PCM * 5);
            synchronized (this) {
                if (closed) {
                    output.close();
                    return;
                }
                line = output;
                System.out.println("[audio] playback ready (48 kHz mono)");
            }
        } catch (LineUnavailableException | IllegalArgumentException | SecurityException ex) {
            if (output != null) {
                output.close();
            }
            System.err.println("[audio] output unavailable: " + ex.getMessage());
        }
    }

    private void playAudio() {
        if (audio.isEmpty()) {
            if (line != null && line.isRunning() && line.available() == line.getBufferSize()) {
                line.stop();
            }
            return;
        }
        if (line == null) {
            audio.clear();
            return;
        }
        try {
            while (!audio.isEmpty()) {
                AudioPacket packet = audio.firstEntry().getValue();
                if (nextSample < 0 || !line.isRunning()
                        || packet.sampleOffset() - nextSample > AudioPacket.SAMPLE_RATE / 10) {
                    line.stop();
                    line.flush();
                    nextSample = packet.sampleOffset();
                    baseSample = nextSample;
                    baseLineFrame = line.getLongFramePosition();
                    line.start();
                }
                if (packet.sampleOffset() < nextSample) {
                    audio.pollFirstEntry();
                    continue;
                }
                long missing = packet.sampleOffset() - nextSample;
                byte[] pcm = missing > 0
                        ? new byte[(int) Math.min(missing, AudioPacket.SAMPLES) * 2]
                        : scaled(packet.pcm(), gain);
                // Never block the network receiver or accumulate stale sound.
                if (line.available() < pcm.length) {
                    return;
                }
                int written = line.write(pcm, 0, pcm.length);
                nextSample += written / AudioPacket.BYTES_PER_SAMPLE;
                if (missing == 0) {
                    audio.pollFirstEntry();
                }
                if (written != pcm.length) {
                    return;
                }
            }
        } catch (IllegalStateException ex) {
            line.close();
            line = null;
            audio.clear();
            System.err.println("[audio] playback stopped: " + ex.getMessage());
        }
    }

    /** Signed 16-bit little-endian samples multiplied by {@code gain}; a copy unless gain is 1. */
    private static byte[] scaled(byte[] pcm, double gain) {
        if (gain >= 1.0) {
            return pcm;
        }
        byte[] out = new byte[pcm.length];
        if (gain <= 0.0) {
            return out;
        }
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            int sample = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            int value = (int) Math.round(sample * gain);
            out[i] = (byte) value;
            out[i + 1] = (byte) (value >> 8);
        }
        return out;
    }

    @Override
    public synchronized void close() {
        closed = true;
        worker.shutdownNow();
        resetBuffer();
        if (line != null) {
            line.close();
            line = null;
        }
    }
}
