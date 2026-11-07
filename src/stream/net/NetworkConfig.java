package stream.net;

/**
 * Tunables for the stream server's listening sockets.
 * Control traffic uses TCP; media will later ride on UDP.
 */
public final class NetworkConfig {

    public static final String DEFAULT_BIND_HOST = "0.0.0.0";
    public static final int DEFAULT_CONTROL_PORT = 8554;
    public static final int DEFAULT_MEDIA_PORT = 5004;
    public static final int DEFAULT_BACKLOG = 50;
    public static final int DEFAULT_SO_TIMEOUT_MS = 0; // blocking reads
    public static final int DEFAULT_THREAD_POOL = 32;

    private final String bindHost;
    private final int controlPort;
    private final int mediaPort;
    private final int backlog;
    private final int soTimeoutMs;
    private final int threadPoolSize;

    public NetworkConfig(
            String bindHost,
            int controlPort,
            int mediaPort,
            int backlog,
            int soTimeoutMs,
            int threadPoolSize) {
        this.bindHost = bindHost;
        this.controlPort = controlPort;
        this.mediaPort = mediaPort;
        this.backlog = backlog;
        this.soTimeoutMs = soTimeoutMs;
        this.threadPoolSize = threadPoolSize;
    }

    public static NetworkConfig defaults() {
        return new NetworkConfig(
                DEFAULT_BIND_HOST,
                DEFAULT_CONTROL_PORT,
                DEFAULT_MEDIA_PORT,
                DEFAULT_BACKLOG,
                DEFAULT_SO_TIMEOUT_MS,
                DEFAULT_THREAD_POOL);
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

    @Override
    public String toString() {
        return "NetworkConfig{host=" + bindHost
                + ", controlPort=" + controlPort
                + ", mediaPort=" + mediaPort
                + ", backlog=" + backlog
                + ", soTimeoutMs=" + soTimeoutMs
                + ", threads=" + threadPoolSize + "}";
    }
}
