package stream;

import stream.net.NetworkConfig;
import stream.server.VideoStreamServer;

/**
 * Entry point: starts the video stream server control + media sockets.
 *
 * Usage:
 *   java stream.ServerMain [controlPort] [mediaPort]
 */
public final class ServerMain {

    private ServerMain() {}

    public static void main(String[] args) throws Exception {
        // Keep socket addresses on IPv4 for simpler lab/local testing.
        System.setProperty("java.net.preferIPv4Stack", "true");

        NetworkConfig defaults = NetworkConfig.defaults();
        int controlPort = defaults.controlPort();
        int mediaPort = defaults.mediaPort();

        if (args.length >= 1) {
            controlPort = Integer.parseInt(args[0]);
        }
        if (args.length >= 2) {
            mediaPort = Integer.parseInt(args[1]);
        }

        NetworkConfig config = new NetworkConfig(
                defaults.bindHost(),
                controlPort,
                mediaPort,
                defaults.backlog(),
                defaults.soTimeoutMs(),
                defaults.threadPoolSize());

        VideoStreamServer server = new VideoStreamServer(config);
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "server-shutdown"));
        server.start();
    }
}
