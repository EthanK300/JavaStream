package server;

import server.net.NetworkConfig;
import server.net.TcpConnection;
import server.net.UdpEndpoint;
import server.session.StreamRegistry;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Accepts TCP control connections and shares one UDP media endpoint
 * for future packet delivery. Blocks in {@link #start()} until stopped.
 */
public final class VideoStreamServer implements AutoCloseable {

    private final NetworkConfig config;
    private final StreamRegistry registry = new StreamRegistry();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private ServerSocket controlServer;
    private UdpEndpoint mediaEndpoint;
    private ExecutorService clientPool;

    public VideoStreamServer(NetworkConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public NetworkConfig config() {
        return config;
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("server already running");
        }

        InetAddress bindAddr = InetAddress.getByName(config.bindHost());
        controlServer = new ServerSocket(config.controlPort(), config.backlog(), bindAddr);
        if (config.soTimeoutMs() > 0) {
            controlServer.setSoTimeout(config.soTimeoutMs());
        }

        mediaEndpoint = UdpEndpoint.bind(config.bindHost(), config.mediaPort());
        clientPool = Executors.newFixedThreadPool(config.threadPoolSize());

        System.out.println("[server] control TCP  " + controlServer.getLocalSocketAddress());
        System.out.println("[server] media   UDP  " + mediaEndpoint.localAddress());
        System.out.println("[server] " + config);

        try {
            acceptLoop();
        } finally {
            close();
        }
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                Socket client = controlServer.accept();
                client.setTcpNoDelay(true);
                if (config.soTimeoutMs() > 0) {
                    client.setSoTimeout(config.soTimeoutMs());
                }
                TcpConnection connection = new TcpConnection(client);
                ClientHandler handler = new ClientHandler(connection, mediaEndpoint, registry);
                clientPool.execute(handler);
            } catch (SocketException ex) {
                if (running.get()) {
                    System.err.println("[server] accept failed: " + ex.getMessage());
                }
            } catch (IOException ex) {
                if (running.get()) {
                    System.err.println("[server] accept I/O: " + ex.getMessage());
                }
            }
        }
    }

    public void stop() {
        running.set(false);
        closeQuietly();
    }

    @Override
    public void close() {
        running.set(false);
        closeQuietly();
    }

    private void closeQuietly() {
        if (controlServer != null && !controlServer.isClosed()) {
            try {
                controlServer.close();
            } catch (IOException ignored) {
                // shutting down
            }
        }
        if (mediaEndpoint != null && !mediaEndpoint.isClosed()) {
            mediaEndpoint.close();
        }
        if (clientPool != null) {
            clientPool.shutdownNow();
            try {
                clientPool.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        System.out.println("[server] stopped");
    }
}
