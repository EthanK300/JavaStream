package client.media;

import common.net.UdpEndpoint;
import common.protocol.MediaPacket;
import common.protocol.AudioPacket;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/** FFmpeg decodes JPEG pictures and PCM sound against one pausable clip clock. */
public final class VideoSender implements AutoCloseable {
    public static final int DEFAULT_FPS = 30;
    private final Process decoder;
    private final Process audioDecoder;
    private final int fps;
    private final AtomicLong bytesSent = new AtomicLong();
    private final AtomicLong packetsSent = new AtomicLong();
    private volatile long framesSent;
    private volatile long framesSkipped;
    private volatile PlaybackClock playbackClock;
    private Thread audioThread;
    private volatile boolean closed;

    public VideoSender(Path file) throws IOException {
        this(file, DEFAULT_FPS);
    }

    public VideoSender(Path file, int fps) throws IOException {
        if (fps != 15 && fps != 30) {
            throw new IllegalArgumentException("fps must be 15 or 30");
        }
        this.fps = fps;
        if (!Files.isRegularFile(file)) {
            throw new IOException("video file does not exist: " + file);
        }
        decoder = new ProcessBuilder("ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error",
                "-i", file.toAbsolutePath().toString(), "-an", "-vf", "fps=" + fps + ",scale=640:-2",
                "-c:v", "mjpeg", "-q:v", "5", "-f", "image2pipe", "pipe:1")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            audioDecoder = new ProcessBuilder("ffmpeg", "-nostdin", "-hide_banner",
                    "-loglevel", "quiet", "-i", file.toAbsolutePath().toString(),
                    "-map", "0:a:0?", "-vn", "-af", "aresample=48000:async=1:first_pts=0",
                    "-ac", "1", "-ar", "48000", "-c:a", "pcm_s16le",
                    "-f", "s16le", "pipe:1").start();
        } catch (IOException ex) {
            decoder.destroyForcibly();
            throw ex;
        }
    }

    /**
     * @param sender   identifies this clip, so viewers reset when a new one starts
     * @param sequence supplies increasing packet numbers, shared across clips so
     *                 viewers never see a frame number go backwards
     * @param muted    while true, audio packets carry silence
     * @param onFrame  receives each JPEG frame after it is sent (local preview)
     * @param onStatus receives a one-line status when the clip ends or fails;
     *                 not called if the sender was closed deliberately
     */
    public void stream(UdpEndpoint socket, SocketAddress server, UUID sender,
            String code, IntSupplier sequence, BooleanSupplier playing, BooleanSupplier muted,
            Consumer<byte[]> onFrame, Consumer<String> onStatus) {
        PlaybackClock clock = new PlaybackClock(playing);
        playbackClock = clock;
        audioThread = new Thread(
                () -> streamAudio(socket, server, sender, code, sequence, clock, muted),
                "audio-sender");
        audioThread.setDaemon(true);
        audioThread.start();
        try (var input = new BufferedInputStream(decoder.getInputStream())) {
            long presentationFrame = 0;
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            int previous = -1;
            int value;
            while (!closed && (value = input.read()) != -1) {
                frame.write(value);
                if (frame.size() > MediaPacket.MAX_FRAME) {
                    throw new IOException("decoded frame exceeds the 1 MiB limit");
                }
                if (previous == 0xff && value == 0xd9) {
                    long presentationMicros = presentationFrame * 1_000_000L / fps;
                    long deadlineMicros = (presentationFrame + 1) * 1_000_000L / fps;
                    presentationFrame++;
                    if (!clock.await(presentationMicros)) {
                        break;
                    }
                    if (clock.positionMicros() >= deadlineMicros) {
                        framesSkipped++;
                        frame.reset();
                        previous = value;
                        continue;
                    }
                    byte[] jpeg = frame.toByteArray();
                    int frameId = sequence.getAsInt();
                    int chunks = (jpeg.length + MediaPacket.MAX_TIMED_CHUNK - 1)
                            / MediaPacket.MAX_TIMED_CHUNK;
                    int index = 0;
                    for (; index < chunks; index++) {
                        long packetTime = presentationMicros
                                + (deadlineMicros - presentationMicros) * index / chunks;
                        // Once started, finish the frame. Scheduler wake-up jitter
                        // near the last chunk must not discard an otherwise complete picture.
                        if (!clock.await(packetTime)) {
                            break;
                        }
                        MediaPacket packet = MediaPacket.ofTimedFrameChunk(
                                code, frameId, sender, presentationMicros, jpeg, index);
                        sendPacket(socket, server, packet);
                    }
                    if (index == chunks) {
                        framesSent++;
                    } else {
                        framesSkipped++;
                    }
                    if (index == chunks) {
                        onFrame.accept(jpeg);
                    }
                    frame.reset();
                }
                previous = value;
            }
            if (!closed) {
                int status = decoder.waitFor();
                // Audio can extend beyond the final video frame.
                audioThread.join();
                clock.finish();
                onStatus.accept(status == 0 ? "clip finished"
                        : "FFmpeg failed with exit code " + status);
                System.out.println(statistics());
            }
        } catch (IOException ex) {
            if (!closed) {
                onStatus.accept("video error: " + ex.getMessage());
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            close();
        }
    }

    private void streamAudio(UdpEndpoint socket, SocketAddress server, UUID clip,
            String code, IntSupplier sequence, PlaybackClock clock, BooleanSupplier muted) {
        long samples = 0;
        try (var input = new BufferedInputStream(audioDecoder.getInputStream())) {
            byte[] buffer = new byte[AudioPacket.MAX_PCM];
            int size;
            while (!closed && (size = input.readNBytes(buffer, 0, buffer.length)) > 0) {
                if (size % AudioPacket.BYTES_PER_SAMPLE != 0) {
                    throw new IOException("incomplete PCM sample from FFmpeg");
                }
                if (!clock.await(samples * 1_000_000L / AudioPacket.SAMPLE_RATE)) {
                    return;
                }
                byte[] pcm = muted.getAsBoolean() ? new byte[size] : Arrays.copyOf(buffer, size);
                AudioPacket audio = new AudioPacket(clip, samples, pcm);
                sendPacket(socket, server, MediaPacket.ofAudio(code, sequence.getAsInt(), audio));
                samples += size / AudioPacket.BYTES_PER_SAMPLE;
            }
            if (!closed) {
                int status = audioDecoder.waitFor();
                System.out.println(samples == 0 ? "[audio] no audio available; playing video"
                        : "[audio] audio track finished");
                if (status != 0 && samples > 0) {
                    System.err.println("[audio] FFmpeg stopped with exit code " + status);
                }
            }
        } catch (IOException ex) {
            if (!closed) {
                System.err.println("[audio] " + ex.getMessage());
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            audioDecoder.destroyForcibly();
        }
    }

    private void sendPacket(UdpEndpoint socket, SocketAddress server, MediaPacket packet)
            throws IOException {
        socket.send(packet.encode(), server);
        bytesSent.addAndGet(packet.chunk().length);
        packetsSent.incrementAndGet();
    }

    public String statistics() {
        PlaybackClock clock = playbackClock;
        double seconds = clock == null ? 0 : clock.positionMicros() / 1_000_000.0;
        double actualFps = seconds > 0 ? framesSent / seconds : 0;
        double megabits = seconds > 0 ? bytesSent.get() * 8 / seconds / 1_000_000 : 0;
        return String.format(Locale.ROOT,
                "[send] target=%d FPS actual=%.1f FPS payload=%.2f Mbps sent=%d skipped=%d packets=%d",
                fps, actualFps, megabits, framesSent, framesSkipped, packetsSent.get());
    }

    /** Both encoders wait against one timeline, which stops during streamer pause. */
    private final class PlaybackClock {
        private final BooleanSupplier playing;
        private long lastUpdate;
        private long elapsedNanos;
        private boolean wasPlaying;
        private boolean stopped;

        PlaybackClock(BooleanSupplier playing) {
            this.playing = playing;
        }

        synchronized long positionMicros() {
            long now = System.nanoTime();
            boolean active = !stopped && playing.getAsBoolean();
            if (lastUpdate != 0 && wasPlaying && active) {
                elapsedNanos += now - lastUpdate;
            }
            lastUpdate = now;
            wasPlaying = active;
            return elapsedNanos / 1000;
        }

        synchronized void finish() {
            positionMicros();
            stopped = true;
        }

        boolean await(long micros) throws InterruptedException {
            while (!closed) {
                long remaining = micros - positionMicros();
                if (playing.getAsBoolean() && remaining <= 0) {
                    return true;
                }
                if (Thread.interrupted()) {
                    throw new InterruptedException("media sender interrupted");
                }
                long waitNanos = remaining > 0 ? Math.min(remaining * 1000, 1_000_000L) : 1_000_000L;
                LockSupport.parkNanos(waitNanos);
            }
            return false;
        }
    }

    @Override
    public void close() {
        closed = true;
        PlaybackClock clock = playbackClock;
        if (clock != null) {
            clock.finish();
        }
        decoder.destroyForcibly();
        audioDecoder.destroyForcibly();
        if (audioThread != null) {
            audioThread.interrupt();
            if (audioThread != Thread.currentThread()) {
                try {
                    audioThread.join(2000);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
