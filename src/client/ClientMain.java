package client;

import client.net.NetworkConfig;
import client.session.ClientRole;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;

/**
 * Entry point for the stream client.
 *
 * Usage:
 *   java client.ClientMain [streamer|viewer] [code] [serverHost] [controlPort]
 *
 * Streamer: video <path> streams a clip; other non-command lines publish text.
 * Viewer: play/pause controls video and stream text. Room chat stays active.
 */
public final class ClientMain {

    private ClientMain() {}

    public static void main(String[] args) throws Exception {
        System.setProperty("java.net.preferIPv4Stack", "true");

        NetworkConfig defaults = NetworkConfig.defaults();
        BufferedReader stdin = new BufferedReader(new InputStreamReader(System.in));

        ParsedArgs parsed = ParsedArgs.parse(args, defaults, stdin);

        NetworkConfig config = new NetworkConfig(
                parsed.host,
                parsed.controlPort,
                defaults.connectTimeoutMs(),
                defaults.mediaBindPort());

        try (StreamClient client = new StreamClient(config)) {
            client.connect();

            String joinReply;
            if (parsed.role == ClientRole.STREAMER) {
                joinReply = client.stream(parsed.code);
            } else {
                joinReply = client.watch(parsed.code);
            }
            if (joinReply == null || !joinReply.startsWith("OK ")) {
                System.err.println("[client] failed to join as " + parsed.role);
                return;
            }

            if (client.role() == ClientRole.STREAMER) {
                System.out.println("[client] streaming with code=" + client.streamCode()
                        + " — share this code with viewers");
                System.out.println("[client] commands: play | pause | teardown | quit");
                System.out.println("[client] any other line is broadcast as stream text to playing viewers");
                System.out.println("[client] video <file path> starts a prerecorded clip (requires FFmpeg)");
            } else {
                System.out.println("[client] watching code=" + client.streamCode());
                System.out.println("[client] commands: play | pause | teardown | quit");
                System.out.println("[client] play/pause toggles video and stream text; any other line goes to room chat");
                client.openVideoWindow();
            }

            String line;
            while ((line = stdin.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String cmd = trimmed.toLowerCase();
                if (client.role() == ClientRole.STREAMER && cmd.startsWith("video ")) {
                    String path = trimmed.substring(6).trim();
                    if (path.length() >= 2 && path.startsWith("\"") && path.endsWith("\"")) {
                        path = path.substring(1, path.length() - 1);
                    }
                    try {
                        client.video(Path.of(path));
                    } catch (java.io.IOException | IllegalArgumentException ex) {
                        System.err.println("[video] " + ex.getMessage());
                    }
                    continue;
                }
                switch (cmd) {
                    case "setup" -> client.setup();
                    case "play" -> client.play();
                    case "pause" -> client.pause();
                    case "teardown", "quit", "exit" -> {
                        client.teardown();
                        return;
                    }
                    default -> {
                        if (client.role() == ClientRole.STREAMER) {
                            client.sendText(line);
                        } else {
                            client.sendChat(line);
                        }
                    }
                }
            }
        }
    }

    private static final class ParsedArgs {
        final ClientRole role;
        final String code;
        final String host;
        final int controlPort;

        ParsedArgs(ClientRole role, String code, String host, int controlPort) {
            this.role = role;
            this.code = code;
            this.host = host;
            this.controlPort = controlPort;
        }

        static ParsedArgs parse(String[] args, NetworkConfig defaults, BufferedReader stdin)
                throws Exception {
            String host = defaults.serverHost();
            int controlPort = defaults.controlPort();
            ClientRole role = null;
            String code = null;
            int i = 0;

            if (args.length > i && isRole(args[i])) {
                role = parseRole(args[i++]);
            }
            if (args.length > i && !isHostOrPort(args[i], role == null)) {
                if (role != null && !looksLikeHost(args[i]) && !isInt(args[i])) {
                    code = args[i++];
                }
            }
            if (args.length > i && looksLikeHost(args[i])) {
                host = args[i++];
            }
            if (args.length > i && isInt(args[i])) {
                controlPort = Integer.parseInt(args[i++]);
            }

            if (role == null) {
                System.out.print("[client] role (streamer/viewer): ");
                System.out.flush();
                String input = stdin.readLine();
                if (input == null || input.isBlank()) {
                    throw new IllegalArgumentException("role required");
                }
                role = parseRole(input.trim());
            }

            if (role == ClientRole.VIEWER && (code == null || code.isBlank())) {
                System.out.print("[client] enter stream code: ");
                System.out.flush();
                code = stdin.readLine();
                if (code == null || code.isBlank()) {
                    throw new IllegalArgumentException("viewer requires a stream code");
                }
            }

            if (role == ClientRole.STREAMER && (code == null || code.isBlank())) {
                System.out.print("[client] stream code (blank = generate): ");
                System.out.flush();
                String input = stdin.readLine();
                if (input != null && !input.isBlank()) {
                    code = input.trim();
                }
            }

            return new ParsedArgs(role, code, host, controlPort);
        }

        private static boolean isRole(String s) {
            String t = s.trim().toLowerCase();
            return t.equals("streamer") || t.equals("viewer")
                    || t.equals("stream") || t.equals("watch");
        }

        private static ClientRole parseRole(String s) {
            String t = s.trim().toLowerCase();
            return switch (t) {
                case "streamer", "stream" -> ClientRole.STREAMER;
                case "viewer", "watch" -> ClientRole.VIEWER;
                default -> throw new IllegalArgumentException("unknown role: " + s);
            };
        }

        private static boolean isInt(String s) {
            try {
                Integer.parseInt(s);
                return true;
            } catch (NumberFormatException ex) {
                return false;
            }
        }

        private static boolean looksLikeHost(String s) {
            return s.contains(".") || s.equals("localhost") || s.equals("::1");
        }

        private static boolean isHostOrPort(String s, boolean allowRole) {
            return looksLikeHost(s) || isInt(s);
        }
    }
}
