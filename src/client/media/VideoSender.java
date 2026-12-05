package client.media;

import common.net.UdpEndpoint;
import common.protocol.MediaPacket;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/** FFmpeg decodes the clip to independent JPEG frames, paced at 15 fps. */
public final class VideoSender implements AutoCloseable {
    private final Process decoder;
    private volatile boolean closed;

    public VideoSender(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException("video file does not exist: " + file);
        }
        decoder = new ProcessBuilder("ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error",
                "-i", file.toAbsolutePath().toString(), "-an", "-vf", "fps=15,scale=640:-2",
                "-c:v", "mjpeg", "-q:v", "5", "-f", "image2pipe", "pipe:1")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }

    /**
     * @param frameIds supplies increasing frame numbers, shared across clips so
     *                 viewers never see a frame number go backwards
     * @param onFrame  receives each JPEG frame after it is sent (local preview)
     * @param onStatus receives a one-line status when the clip ends or fails;
     *                 not called if the sender was closed deliberately
     */
    public void stream(UdpEndpoint socket, SocketAddress server,
            String code, IntSupplier frameIds, BooleanSupplier playing,
            Consumer<byte[]> onFrame, Consumer<String> onStatus) {
        try (var input = new BufferedInputStream(decoder.getInputStream())) {
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            int previous = -1;
            int value;
            while (!closed && (value = input.read()) != -1) {
                frame.write(value);
                if (frame.size() > MediaPacket.MAX_FRAME) {
                    throw new IOException("decoded frame exceeds the 1 MiB limit");
                }
                if (previous == 0xff && value == 0xd9) {
                    while (!closed && !playing.getAsBoolean()) {
                        Thread.sleep(50);
                    }
                    if (closed) {
                        break;
                    }
                    long started = System.nanoTime();
                    byte[] jpeg = frame.toByteArray();
                    int frameId = frameIds.getAsInt();
                    for (int index = 0; index < MediaPacket.chunkCount(jpeg.length); index++) {
                        MediaPacket packet = MediaPacket.ofFrameChunk(code, frameId, jpeg, index);
                        socket.send(packet.encode(), server);
                        // Spread the packet burst to reduce receiver socket overruns.
                        Thread.sleep(1);
                    }
                    onFrame.accept(jpeg);
                    frame.reset();
                    long remaining = 66_666_667L - (System.nanoTime() - started);
                    if (remaining > 0) {
                        TimeUnit.NANOSECONDS.sleep(remaining);
                    }
                }
                previous = value;
            }
            if (!closed) {
                int status = decoder.waitFor();
                onStatus.accept(status == 0 ? "clip finished"
                        : "FFmpeg failed with exit code " + status);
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

    @Override
    public void close() {
        closed = true;
        decoder.destroyForcibly();
    }
}
