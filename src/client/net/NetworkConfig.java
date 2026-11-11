package client.net;

/**
 * Client-side connection defaults for the control TCP channel
 * and local UDP media receive socket.
 */
public final class NetworkConfig {

    public static final String DEFAULT_SERVER_HOST = "127.0.0.1";
    public static final int DEFAULT_CONTROL_PORT = 8554;
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 5_000;
    /** 0 = OS-assigned ephemeral UDP port for media receive. */
    public static final int DEFAULT_MEDIA_BIND_PORT = 0;

    private final String serverHost;
    private final int controlPort;
    private final int connectTimeoutMs;
    private final int mediaBindPort;

    public NetworkConfig(
            String serverHost,
            int controlPort,
            int connectTimeoutMs,
            int mediaBindPort) {
        this.serverHost = serverHost;
        this.controlPort = controlPort;
        this.connectTimeoutMs = connectTimeoutMs;
        this.mediaBindPort = mediaBindPort;
    }

    public static NetworkConfig defaults() {
        return new NetworkConfig(
                DEFAULT_SERVER_HOST,
                DEFAULT_CONTROL_PORT,
                DEFAULT_CONNECT_TIMEOUT_MS,
                DEFAULT_MEDIA_BIND_PORT);
    }

    public String serverHost() {
        return serverHost;
    }

    public int controlPort() {
        return controlPort;
    }

    public int connectTimeoutMs() {
        return connectTimeoutMs;
    }

    public int mediaBindPort() {
        return mediaBindPort;
    }

    @Override
    public String toString() {
        return "NetworkConfig{server=" + serverHost
                + ":" + controlPort
                + ", connectTimeoutMs=" + connectTimeoutMs
                + ", mediaBindPort=" + mediaBindPort + "}";
    }
}
