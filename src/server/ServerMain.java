package server;

import common.cli.ArgParser;
import server.net.NetworkConfig;

import java.util.Set;

/**
 * Entry point for the video stream server.
 *
 * Usage:
 *   java server.ServerMain [--bind HOST] [--port PORT] [--media-port PORT] [--max-viewers N]
 */
public final class ServerMain {

    private static final String USAGE =
            "usage: server.ServerMain [--bind HOST] [--port PORT] [--media-port PORT] [--max-viewers N]";

    private ServerMain() {}

    public static void main(String[] args) throws Exception {
        System.setProperty("java.net.preferIPv4Stack", "true");

        NetworkConfig config;
        try {
            config = parse(args);
        } catch (IllegalArgumentException ex) {
            System.err.println("[server] " + ex.getMessage());
            System.err.println(USAGE);
            System.exit(2);
            return;
        }
        if (config == null) {
            System.out.println(USAGE);
            return;
        }

        VideoStreamServer server = new VideoStreamServer(config);
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "server-shutdown"));
        server.start();
    }

    /** @return null when --help was requested */
    private static NetworkConfig parse(String[] args) {
        ArgParser parser = ArgParser.parse(
                args,
                Set.of("bind", "port", "media-port", "max-viewers"),
                Set.of("help"),
                0);
        if (parser.flag("help")) {
            return null;
        }

        NetworkConfig defaults = NetworkConfig.defaults();
        int controlPort = parser.port("port", defaults.controlPort(), false);
        int mediaPort = parser.port("media-port", defaults.mediaPort(), false);
        int maxViewers = parser.intValue(
                "max-viewers", defaults.maxViewersPerRoom(), 1, defaults.threadPoolSize() - 1);

        return new NetworkConfig(
                parser.host("bind", defaults.bindHost()),
                controlPort,
                mediaPort,
                defaults.backlog(),
                defaults.soTimeoutMs(),
                defaults.threadPoolSize(),
                maxViewers);
    }
}
