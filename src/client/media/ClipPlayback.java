package client.media;

import common.protocol.AudioPacket;
import common.protocol.MediaPacket;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.TreeMap;
import java.util.UUID;
import java.util.Locale;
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
    private long framesCompleted;
    private long framesDisplayed;
    private long framesDropped;
    private long bytesReceived;
    private long packetsReceived;
    private long audioSkipped;
    private long silenceSamples;
    private long maxSyncErrorMicros;
    private long statisticsStarted;
    private long pausedAt;
    private long pausedNanos;
    private long lastMediaNanos;
    private long lastPlaybackNanos;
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
        if (statisticsStarted != 0) {
            if (playing && pausedAt != 0) {
                pausedNanos += System.nanoTime() - pausedAt;
                pausedAt = 0;
            } else if (!playing) {
                pausedAt = System.nanoTime();
            }
        }
        resetBuffer();
    }

    /** Prepare the sound device before PLAY allows media onto the UDP socket. */
    public void prepareAudio() {
        if (claimAudioDevice()) {
            openAudio();
        }
    }

    public synchronized void accept(AudioPacket packet) {
        if (!playing || closed || !selectClip(packet.clip())) {
            return;
        }
        bytesReceived += packet.pcm().length;
        packetsReceived++;
        lastMediaNanos = System.nanoTime();
        if (nextSample >= 0 && packet.sampleOffset() < nextSample) {
            audioSkipped++;
            return;
        }
        initializeClock(packet.sampleOffset() * 1_000_000L / AudioPacket.SAMPLE_RATE);
        lastAudioArrival = System.nanoTime();
        audio.putIfAbsent(packet.sampleOffset(), packet);
        // At most half a second of PCM can be waiting in memory.
        while (audio.size() > 50) {
            audio.pollFirstEntry();
            audioSkipped++;
        }
    }

    public synchronized void accept(MediaPacket packet) {
        UUID incoming = packet.clip() == null ? new UUID(0, 0) : packet.clip();
        if (!playing || closed || !selectClip(incoming)) {
            return;
        }
        bytesReceived += packet.chunk().length;
        packetsReceived++;
        lastMediaNanos = System.nanoTime();
        byte[] jpeg = assembler.accept(packet);
        if (jpeg == null) {
            return;
        }
        framesCompleted++;
        // Older senders have frame numbers rather than clip timestamps.
        long micros = packet.clip() != null ? packet.position()
                : Math.max(lastVideo + 1, readyAt == 0 ? 0
                        : originMicros + (System.nanoTime() - originNanos) / 1000);
        initializeClock(micros);
        video.put(micros, jpeg);
        // Include the sound device's own output latency as well as network jitter.
        while (video.size() > 32) {
            video.pollFirstEntry();
            framesDropped++;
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
        framesCompleted = 0;
        framesDisplayed = 0;
        framesDropped = 0;
        bytesReceived = 0;
        packetsReceived = 0;
        audioSkipped = 0;
        silenceSamples = 0;
        maxSyncErrorMicros = 0;
        statisticsStarted = 0;
        pausedAt = 0;
        pausedNanos = 0;
        lastMediaNanos = 0;
        lastPlaybackNanos = 0;
        assembler.resetStatistics();
        return true;
    }

    private void initializeClock(long micros) {
        if (readyAt == 0) {
            originMicros = micros;
            originNanos = System.nanoTime() + BUFFER_NANOS;
            readyAt = originNanos;
            if (statisticsStarted == 0) {
                statisticsStarted = System.nanoTime();
            }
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
        boolean pendingAudio;
        synchronized (this) {
            pendingAudio = playing && !audio.isEmpty();
        }
        if (pendingAudio) {
            prepareAudio();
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
                    framesDisplayed++;
                    lastPlaybackNanos = System.nanoTime();
                    if (line != null && nextSample >= 0) {
                        long audioMicros = (baseSample + line.getLongFramePosition() - baseLineFrame)
                                * 1_000_000L / AudioPacket.SAMPLE_RATE;
                        maxSyncErrorMicros = Math.max(maxSyncErrorMicros,
                                Math.abs(audioMicros - lastVideo));
                    }
                } else if (frameGeneration == generation) {
                    framesDropped++;
                }
            }
        } catch (IOException ex) {
            synchronized (this) {
                framesDropped++;
            }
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
            var due = video.headMap(lastVideo, true);
            framesDropped += due.size() - 1;
            due.clear();
            return frame.getValue();
        }
        return null;
    }

    private synchronized boolean claimAudioDevice() {
        if (!closed && !deviceAttempted) {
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
                lastPlaybackNanos = System.nanoTime();
                if (missing > 0) {
                    silenceSamples += written / AudioPacket.BYTES_PER_SAMPLE;
                }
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

    public synchronized String statistics() {
        long end = pausedAt != 0 ? pausedAt : System.nanoTime();
        end = Math.min(end, Math.max(lastMediaNanos, lastPlaybackNanos));
        double seconds = statisticsStarted == 0 ? 0
                : Math.max(0, end - statisticsStarted - pausedNanos) / 1_000_000_000.0;
        return String.format(Locale.ROOT,
                "[receive] display=%.1f FPS payload=%.2f Mbps complete=%d displayed=%d"
                        + " dropped=%d incomplete=%d packets=%d audioSkipped=%d silence=%.0f ms maxSync=%.0f ms",
                seconds > 0 ? framesDisplayed / seconds : 0,
                seconds > 0 ? bytesReceived * 8 / seconds / 1_000_000 : 0,
                framesCompleted, framesDisplayed, framesDropped, assembler.incompleteFrames(),
                packetsReceived, audioSkipped, silenceSamples * 1000.0 / AudioPacket.SAMPLE_RATE,
                maxSyncErrorMicros / 1000.0);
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
