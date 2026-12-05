package client;

import client.net.NetworkConfig;
import client.media.VideoSender;
import client.session.ClientRole;
import common.cli.ArgParser;
import common.protocol.StreamCode;

import java.awt.GraphicsEnvironment;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Entry point for the stream client.
 *
 * Usage:
 *   java client.ClientMain [streamer|viewer] [CODE] [--host HOST] [--port PORT] [--media-port PORT] [--fps 15|30]
 *
 * Streamer: video <path> streams a clip; text <message> publishes stream text.
 * Both roles: non-command lines (or chat <message>) post to room chat.
 * Viewer: play/pause controls video and stream text. Room chat stays active.
 * Closing the viewer's video window leaves the room and exits.
 */
public final class ClientMain {

    private static final String USAGE =
            "usage: client.ClientMain [streamer|viewer] [CODE]"
                    + " [--host HOST] [--port PORT] [--media-port PORT] [--fps 15|30]\n"
                    + "  CODE: " + StreamCode.describeRule()
                    + " (streamers may omit it to get a generated one)\n"
                    + "  viewers need a graphical display; streaming video needs ffmpeg on PATH";

    private static final String STDIN_EOF = "\u0000EOF";
    private static final String WINDOW_CLOSED = "\u0000WINDOW_CLOSED";

    private ClientMain() {}

    public static void main(String[] args) {
        System.exit(run(args));
    }

    /** @return process exit code */
    private static int run(String[] args) {
        System.setProperty("java.net.preferIPv4Stack", "true");

        BufferedReader stdin = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8));

        Options options;
        try {
            options = Options.parse(args, stdin);
        } catch (IllegalArgumentException | IOException ex) {
            System.err.println("[client] " + ex.getMessage());
            System.err.println(USAGE);
            return 2;
        }
        if (options == null) {
            System.out.println(USAGE);
            return 0;
        }

        if (options.role == ClientRole.VIEWER && GraphicsEnvironment.isHeadless()) {
            System.err.println("[client] no graphical display available: viewers need one to show video.");
            System.err.println("[client] run from a desktop session (DISPLAY must be set),"
                    + " or use X11 forwarding (ssh -X).");
            return 1;
        }

        try (StreamClient client = new StreamClient(options.config, options.fps)) {
            client.connect();

            String joinReply = options.role == ClientRole.STREAMER
                    ? client.stream(options.code)
                    : client.watch(options.code);
            if (joinReply == null || !joinReply.startsWith("OK ")) {
                System.err.println("[client] failed to join as " + options.role);
                return 1;
            }

            BlockingQueue<String> input = new LinkedBlockingQueue<>();
            if (client.role() == ClientRole.STREAMER) {
                System.out.println("[client] streaming with code=" + client.streamCode()
                        + " — share this code with viewers");
                System.out.println("[client] commands:");
                System.out.println("  video <file>     stream a clip with audio (requires ffmpeg)");
                System.out.println("  text <message>   send stream text to playing viewers");
                System.out.println("  pause | play     pause / resume video, audio and stream text");
                System.out.println("  chat <message>   send to room chat (use when the message starts with a command word)");
                System.out.println("  quit             end the stream and close the room");
                System.out.println("  anything else is sent to the room chat");
            } else {
                System.out.println("[client] watching code=" + client.streamCode());
                System.out.println("[client] commands:");
                System.out.println("  play | pause     start / pause video, audio and stream text");
                System.out.println("  chat <message>   send to room chat (use when the message starts with a command word)");
                System.out.println("  quit             leave the room (closing the video window does the same)");
                System.out.println("  anything else is sent to the room chat");
                try {
                    client.openVideoWindow(() -> input.offer(WINDOW_CLOSED));
                } catch (Exception ex) {
                    System.err.println("[client] could not open the video window: " + describe(ex));
                    return 1;
                }
            }
            System.out.println("  stats            show frame rates, media payload Mbps and dropped frames");

            startStdinPump(stdin, input);
            runInputLoop(client, input);
            return 0;
        } catch (IOException ex) {
            System.err.println("[client] " + ex.getMessage());
            return 1;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return 1;
        }
    }

    private static String describe(Throwable ex) {
        Throwable root = ex;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.getMessage() != null ? root.getMessage() : root.getClass().getSimpleName();
    }

    private static void startStdinPump(BufferedReader stdin, BlockingQueue<String> lines) {
        Thread pump = new Thread(() -> {
            try {
                String line;
                while ((line = stdin.readLine()) != null) {
                    lines.offer(line);
                }
            } catch (IOException ignored) {
                // treat as EOF
            }
            lines.offer(STDIN_EOF);
        }, "stdin-pump");
        pump.setDaemon(true);
        pump.start();
    }

    private static void runInputLoop(StreamClient client, BlockingQueue<String> input)
            throws InterruptedException {
        while (!client.isEnded()) {
            String line = input.poll(200, TimeUnit.MILLISECONDS);
            if (line == null) {
                continue;
            }
            if (line == STDIN_EOF) {
                quit(client);
                return;
            }
            if (line == WINDOW_CLOSED) {
                System.out.println("[client] video window closed, leaving the room");
                quit(client);
                return;
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int space = trimmed.indexOf(' ');
            String cmd = (space < 0 ? trimmed : trimmed.substring(0, space)).toLowerCase(Locale.ROOT);
            String rest = space < 0 ? "" : trimmed.substring(space + 1).trim();
            try {
                switch (cmd) {
                    case "setup" -> client.setup();
                    case "play" -> client.play();
                    case "pause" -> client.pause();
                    case "stats" -> client.printStatistics();
                    case "chat" -> client.sendChat(rest);
                    case "teardown", "quit", "exit" -> {
                        quit(client);
                        return;
                    }
                    default -> {
                        if (cmd.equals("video") && client.role() == ClientRole.STREAMER) {
                            String path = rest;
                            if (path.length() >= 2 && path.startsWith("\"") && path.endsWith("\"")) {
                                path = path.substring(1, path.length() - 1);
                            }
                            try {
                                client.video(Path.of(path));
                            } catch (IOException ex) {
                                System.err.println("[video] " + ex.getMessage());
                            }
                        } else if (cmd.equals("text") && client.role() == ClientRole.STREAMER) {
                            client.sendText(rest);
                        } else {
                            client.sendChat(line);
                        }
                    }
                }
            } catch (IllegalStateException | IllegalArgumentException ex) {
                System.out.println("[client] error: " + ex.getMessage());
            } catch (IOException ex) {
                if (!client.isEnded()) {
                    System.err.println("[client] " + ex.getMessage());
                }
                return;
            }
        }
    }

    private static void quit(StreamClient client) {
        try {
            client.teardown();
        } catch (IOException ex) {
            System.err.println("[client] teardown failed: " + ex.getMessage());
        }
    }

    private static final class Options {
        final ClientRole role;
        final String code;
        final NetworkConfig config;
        final int fps;

        Options(ClientRole role, String code, NetworkConfig config, int fps) {
            this.role = role;
            this.code = code;
            this.config = config;
            this.fps = fps;
        }

        /** @return null when --help was requested */
        static Options parse(String[] args, BufferedReader stdin) throws IOException {
            ArgParser parser = ArgParser.parse(
                    args,
                    Set.of("host", "port", "media-port", "fps"),
                    Set.of("help"),
                    2);
            if (parser.flag("help")) {
                return null;
            }

            NetworkConfig defaults = NetworkConfig.defaults();
            int fps = parser.intValue("fps", VideoSender.DEFAULT_FPS, 15, 30);
            if (fps != 15 && fps != 30) {
                throw new IllegalArgumentException("fps must be 15 or 30");
            }
            NetworkConfig config = new NetworkConfig(
                    parser.host("host", defaults.serverHost()),
                    parser.port("port", defaults.controlPort(), false),
                    defaults.connectTimeoutMs(),
                    parser.port("media-port", defaults.mediaBindPort(), true));

            String roleRaw = parser.positional(0).orElse(null);
            if (roleRaw == null) {
                roleRaw = prompt(stdin, "role (streamer/viewer): ");
            }
            ClientRole role = parseRole(roleRaw);

            String code = parser.positional(1).orElse(null);
            if (code == null) {
                code = prompt(stdin, role == ClientRole.STREAMER
                        ? "stream code (blank = generate): "
                        : "enter stream code: ");
            }
            if (code.isBlank()) {
                if (role == ClientRole.VIEWER) {
                    throw new IllegalArgumentException("viewer requires a stream code");
                }
                code = null;
            } else {
                String raw = code;
                code = StreamCode.parse(raw).orElseThrow(() -> new IllegalArgumentException(
                        "invalid stream code '" + raw + "' (" + StreamCode.describeRule() + ")"));
            }
            return new Options(role, code, config, fps);
        }

        private static String prompt(BufferedReader stdin, String label) throws IOException {
            System.out.print("[client] " + label);
            System.out.flush();
            String input = stdin.readLine();
            if (input == null) {
                throw new IllegalArgumentException("unexpected end of input");
            }
            return input.trim();
        }

        private static ClientRole parseRole(String raw) {
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "streamer", "stream" -> ClientRole.STREAMER;
                case "viewer", "watch" -> ClientRole.VIEWER;
                default -> throw new IllegalArgumentException(
                        "role must be streamer or viewer, got '" + raw + "'");
            };
        }
    }
}
