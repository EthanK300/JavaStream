package server;

import server.net.NetworkConfig;

/**
 * Entry point for the video stream server.
 *
 * Usage:
 *   java server.ServerMain [controlPort] [mediaPort]
 */
public final class ServerMain {

    private ServerMain() {}

    public static void main(String[] args) throws Exception {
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
