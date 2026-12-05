package client.media;

import common.net.UdpEndpoint;
import common.protocol.MediaPacket;
import media.VideoPacket;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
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

    public void stream(UdpEndpoint socket, SocketAddress server, UUID sender,
            String code, IntSupplier sequence, BooleanSupplier playing) {
        try (var input = new BufferedInputStream(decoder.getInputStream())) {
            long frameId = System.currentTimeMillis() * 1000;
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            int previous = -1;
            int value;
            while (!closed && (value = input.read()) != -1) {
                frame.write(value);
                if (frame.size() > VideoPacket.MAX_FRAME) {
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
                    for (int index = 0; index < (jpeg.length + VideoPacket.CHUNK - 1)
                            / VideoPacket.CHUNK; index++) {
                        byte[] payload = VideoPacket.encode(sender, frameId, jpeg, index);
                        MediaPacket packet = new MediaPacket(code, sequence.getAsInt(),
                                System.currentTimeMillis(), payload);
                        socket.send(packet.encode(), server);
                        // Spread the packet burst to reduce receiver socket overruns.
                        Thread.sleep(1);
                    }
                    frameId++;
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
                System.out.println(status == 0 ? "[video] clip finished"
                        : "[video] FFmpeg failed with exit code " + status);
            }
        } catch (IOException ex) {
            if (!closed) {
                System.err.println("[video] " + ex.getMessage());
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
