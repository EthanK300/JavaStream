package server;

import common.net.TcpConnection;
import common.net.UdpEndpoint;
import server.media.MediaRelay;
import server.net.NetworkConfig;
import server.session.StreamRegistry;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Accepts TCP control connections and runs a {@link MediaRelay} on one shared
 * UDP media endpoint. Blocks in {@link #start()} until stopped.
 */
public final class VideoStreamServer implements AutoCloseable {

    private final NetworkConfig config;
    private final StreamRegistry registry;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    private ServerSocket controlServer;
    private UdpEndpoint mediaEndpoint;
    private ExecutorService clientPool;
    private Thread relayThread;
    private final Set<ClientHandler> handlers = ConcurrentHashMap.newKeySet();

    public VideoStreamServer(NetworkConfig config) {
        this.config = Objects.requireNonNull(config, "config");
        this.registry = new StreamRegistry(config.maxViewersPerRoom());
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
        relayThread = new Thread(new MediaRelay(mediaEndpoint, registry), "media-relay");
        relayThread.setDaemon(true);
        relayThread.start();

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
                ClientHandler handler = new ClientHandler(
                        connection, mediaEndpoint, registry, handlers::remove);
                handlers.add(handler);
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
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        if (controlServer != null && !controlServer.isClosed()) {
            try {
                controlServer.close();
            } catch (IOException ignored) {
                // shutting down
            }
        }
        List<ClientHandler> active = new ArrayList<>(handlers);
        if (!active.isEmpty()) {
            System.out.println("[server] shutting down, disconnecting " + active.size() + " client(s)");
        }
        // Notify everyone before disconnecting anyone, so viewers learn the real
        // reason instead of seeing their streamer's room close first.
        for (ClientHandler handler : active) {
            handler.notifyServerShutdown();
        }
        for (ClientHandler handler : active) {
            handler.shutdown();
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
