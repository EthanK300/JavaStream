package server.net;

/**
 * Tunables for the stream server's listening sockets and rooms.
 * Control traffic uses TCP; media rides on UDP.
 */
public final class NetworkConfig {

    public static final String DEFAULT_BIND_HOST = "0.0.0.0";
    public static final int DEFAULT_CONTROL_PORT = 8554;
    public static final int DEFAULT_MEDIA_PORT = 5004;
    public static final int DEFAULT_BACKLOG = 50;
    public static final int DEFAULT_SO_TIMEOUT_MS = 0;
    /** One thread per control connection, so this caps concurrent clients. */
    public static final int DEFAULT_THREAD_POOL = 256;
    public static final int DEFAULT_MAX_VIEWERS_PER_ROOM = 32;

    private final String bindHost;
    private final int controlPort;
    private final int mediaPort;
    private final int backlog;
    private final int soTimeoutMs;
    private final int threadPoolSize;
    private final int maxViewersPerRoom;

    public NetworkConfig(
            String bindHost,
            int controlPort,
            int mediaPort,
            int backlog,
            int soTimeoutMs,
            int threadPoolSize,
            int maxViewersPerRoom) {
        this.bindHost = bindHost;
        this.controlPort = controlPort;
        this.mediaPort = mediaPort;
        this.backlog = backlog;
        this.soTimeoutMs = soTimeoutMs;
        this.threadPoolSize = threadPoolSize;
        this.maxViewersPerRoom = maxViewersPerRoom;
    }

    public static NetworkConfig defaults() {
        return new NetworkConfig(
                DEFAULT_BIND_HOST,
                DEFAULT_CONTROL_PORT,
                DEFAULT_MEDIA_PORT,
                DEFAULT_BACKLOG,
                DEFAULT_SO_TIMEOUT_MS,
                DEFAULT_THREAD_POOL,
                DEFAULT_MAX_VIEWERS_PER_ROOM);
    }

    public String bindHost() {
        return bindHost;
    }

    public int controlPort() {
        return controlPort;
    }

    public int mediaPort() {
        return mediaPort;
    }

    public int backlog() {
        return backlog;
    }

    public int soTimeoutMs() {
        return soTimeoutMs;
    }

    public int threadPoolSize() {
        return threadPoolSize;
    }

    public int maxViewersPerRoom() {
        return maxViewersPerRoom;
    }

    @Override
    public String toString() {
        return "NetworkConfig{host=" + bindHost
                + ", controlPort=" + controlPort
                + ", mediaPort=" + mediaPort
                + ", backlog=" + backlog
                + ", soTimeoutMs=" + soTimeoutMs
                + ", threads=" + threadPoolSize
                + ", maxViewersPerRoom=" + maxViewersPerRoom + "}";
    }
}
