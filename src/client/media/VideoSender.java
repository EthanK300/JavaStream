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
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/** FFmpeg supplies file media or the live Windows desktop to the same UDP pipeline. */
public final class VideoSender implements AutoCloseable {
    public static final int DEFAULT_FPS = 30;
    private final Process decoder;
    private final Process audioDecoder;
    private final int fps;
    private final boolean live;
    private final WindowsLoopbackCapture desktopAudio;
    private final AtomicLong bytesSent = new AtomicLong();
    private final AtomicLong packetsSent = new AtomicLong();
    private volatile long framesSent;
    private final AtomicLong framesSkipped = new AtomicLong();
    private volatile PlaybackClock playbackClock;
    private Thread audioThread;
    private Thread videoReader;
    private volatile boolean videoFinished;
    private volatile IOException videoFailure;
    private volatile boolean closed;

    public VideoSender(Path file) throws IOException {
        this(file, DEFAULT_FPS);
    }

    public VideoSender(Path file, int fps) throws IOException {
        this(file, fps, false);
    }

    public static VideoSender screen(int fps) throws IOException {
        return new VideoSender(null, fps, true);
    }

    private VideoSender(Path file, int fps, boolean live) throws IOException {
        if (fps != 15 && fps != 30) {
            throw new IllegalArgumentException("fps must be 15 or 30");
        }
        this.fps = fps;
        this.live = live;
        if (!live && !Files.isRegularFile(file)) {
            throw new IOException("video file does not exist: " + file);
        }
        desktopAudio = live ? new WindowsLoopbackCapture() : null;
        Process video = null;
        Process audio = null;
        try {
            List<String> videoArgs = new ArrayList<>(List.of(
                    "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error"));
            if (live) {
                videoArgs.addAll(List.of("-f", "gdigrab", "-framerate", Integer.toString(fps),
                        "-draw_mouse", "1", "-i", "desktop"));
            } else {
                videoArgs.addAll(List.of("-i", file.toAbsolutePath().toString()));
            }
            videoArgs.addAll(List.of("-an", "-vf", "fps=" + fps + ",scale=640:-2",
                    "-c:v", "mjpeg", "-q:v", "5", "-f", "image2pipe",
                    "-flush_packets", "1", "pipe:1"));
            video = new ProcessBuilder(videoArgs).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            List<String> audioArgs = new ArrayList<>(List.of(
                    "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", live ? "error" : "quiet"));
            if (live) {
                audioArgs.addAll(List.of("-f", "wav", "-probesize", "64", "-analyzeduration", "0",
                        "-i", "pipe:0"));
            } else {
                audioArgs.addAll(List.of("-i", file.toAbsolutePath().toString(), "-map", "0:a:0?"));
            }
            audioArgs.addAll(List.of("-vn", "-af", "aresample=48000:async=1:first_pts=0",
                    "-ac", "1", "-ar", "48000", "-c:a", "pcm_s16le",
                    "-f", "s16le", "-flush_packets", "1", "pipe:1"));
            audio = new ProcessBuilder(audioArgs).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            if (desktopAudio != null) {
                desktopAudio.pipeTo(audio);
            }
        } catch (IOException | RuntimeException ex) {
            if (desktopAudio != null) {
                desktopAudio.close();
            }
            if (video != null) {
                video.destroyForcibly();
            }
            if (audio != null) {
                audio.destroyForcibly();
            }
            throw ex;
        }
        decoder = video;
        audioDecoder = audio;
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
                () -> streamAudio(socket, server, sender, code, sequence, clock, muted, onStatus),
                "audio-sender");
        audioThread.setDaemon(true);
        audioThread.start();
        BlockingQueue<CapturedFrame> frames = new ArrayBlockingQueue<>(live ? 1 : 2);
        videoReader = new Thread(() -> readFrames(frames, clock), "video-capture-reader");
        videoReader.setDaemon(true);
        videoReader.start();
        try {
            while (!closed) {
                CapturedFrame captured = frames.poll(50, TimeUnit.MILLISECONDS);
                if (captured == null) {
                    if (videoFinished) {
                        break;
                    }
                    continue;
                }
                long presentationMicros = captured.micros();
                long deadlineMicros = presentationMicros + 1_000_000L / fps;
                if (!clock.await(presentationMicros)) {
                    break;
                }
                if (clock.positionMicros() >= deadlineMicros) {
                    framesSkipped.incrementAndGet();
                    continue;
                }
                byte[] jpeg = captured.jpeg();
                int frameId = sequence.getAsInt();
                int chunks = (jpeg.length + MediaPacket.MAX_TIMED_CHUNK - 1)
                        / MediaPacket.MAX_TIMED_CHUNK;
                int index = 0;
                for (; index < chunks; index++) {
                    long packetTime = presentationMicros
                            + (deadlineMicros - presentationMicros) * index / chunks;
                    // Complete a started frame despite scheduler wake-up jitter.
                    if (!clock.await(packetTime)) {
                        break;
                    }
                    MediaPacket packet = MediaPacket.ofTimedFrameChunk(
                            code, frameId, sender, presentationMicros, jpeg, index);
                    sendPacket(socket, server, packet);
                }
                if (index == chunks) {
                    framesSent++;
                    onFrame.accept(jpeg);
                } else {
                    framesSkipped.incrementAndGet();
                }
            }
            if (!closed) {
                if (videoFailure != null) {
                    throw videoFailure;
                }
                int status = decoder.waitFor();
                if (live) {
                    throw new IOException("Windows screen capture stopped (FFmpeg exit " + status + ")");
                }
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

    private record CapturedFrame(byte[] jpeg, long micros) {}

    private void readFrames(BlockingQueue<CapturedFrame> frames, PlaybackClock clock) {
        try (var input = new BufferedInputStream(decoder.getInputStream())) {
            long number = 0;
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
            int previous = -1;
            int value;
            while (!closed && (value = input.read()) != -1) {
                jpeg.write(value);
                if (jpeg.size() > MediaPacket.MAX_FRAME) {
                    throw new IOException("decoded frame exceeds the 1 MiB limit");
                }
                if (previous == 0xff && value == 0xd9) {
                    long micros = live ? clock.positionMicros() : number * 1_000_000L / fps;
                    CapturedFrame captured = new CapturedFrame(jpeg.toByteArray(), micros);
                    number++;
                    if (live) {
                        if (!frames.offer(captured)) {
                            if (frames.poll() != null) {
                                framesSkipped.incrementAndGet();
                            }
                            frames.offer(captured);
                        }
                    } else {
                        frames.put(captured);
                    }
                    jpeg.reset();
                }
                previous = value;
            }
        } catch (IOException ex) {
            if (!closed) {
                videoFailure = ex;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            videoFinished = true;
        }
    }

    private void streamAudio(UdpEndpoint socket, SocketAddress server, UUID clip,
            String code, IntSupplier sequence, PlaybackClock clock, BooleanSupplier muted,
            Consumer<String> onStatus) {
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
                if (live) {
                    throw new IOException("Windows system audio capture stopped (FFmpeg exit " + status + ")");
                }
                System.out.println(samples == 0 ? "[audio] no audio available; playing video"
                        : "[audio] audio track finished");
                if (status != 0 && samples > 0) {
                    System.err.println("[audio] FFmpeg stopped with exit code " + status);
                }
            }
        } catch (IOException ex) {
            if (!closed) {
                if (live) {
                    onStatus.accept("screen sharing error: " + ex.getMessage());
                    close();
                } else {
                    System.err.println("[audio] " + ex.getMessage());
                }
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
                fps, actualFps, megabits, framesSent, framesSkipped.get(), packetsSent.get());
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
            if (live) {
                lastUpdate = desktopAudio.startedNanos();
                wasPlaying = true;
            }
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
        if (desktopAudio != null) {
            desktopAudio.close();
        }
        decoder.destroyForcibly();
        audioDecoder.destroyForcibly();
        if (videoReader != null) {
            videoReader.interrupt();
            try {
                videoReader.join(2000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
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
