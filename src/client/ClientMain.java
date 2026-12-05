package client;

import client.net.NetworkConfig;
import client.media.VideoSender;
import client.session.ClientRole;
import client.session.SessionState;
import client.ui.LauncherWindow;
import client.ui.StreamWindow;
import common.cli.ArgParser;
import common.protocol.StreamCode;

import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;

/**
 * Entry point for the stream client. Without a role (or as a viewer without a
 * code) it opens a {@link LauncherWindow} start screen; then a
 * {@link StreamWindow} for either role. Viewers start playing automatically.
 * The terminal accepts the same commands as a fallback.
 *
 * Usage:
 *   java client.ClientMain [streamer|viewer] [CODE] [--host HOST] [--port PORT] [--media-port PORT] [--fps 15|30]
 *
 * Terminal commands: play | pause | mute | unmute | chat <msg> | quit, plus for
 * streamers video <file> | text <msg> and for viewers volume <0-100>.
 * Any other line is room chat.
 * Closing the window leaves the room (streamer: ends the stream) and exits.
 */
public final class ClientMain {

    private static final String USAGE =
            "usage: client.ClientMain [streamer|viewer] [CODE]"
                    + " [--host HOST] [--port PORT] [--media-port PORT] [--fps 15|30]\n"
                    + "  with no role (or a viewer with no code) a start screen opens instead\n"
                    + "  CODE: " + StreamCode.describeRule()
                    + " (streamers may omit it to get a generated one)\n"
                    + "  needs a graphical display; streaming video needs ffmpeg on PATH";

    private ClientMain() {}

    public static void main(String[] args) {
        System.exit(run(args));
    }

    /** @return process exit code */
    private static int run(String[] args) {
        System.setProperty("java.net.preferIPv4Stack", "true");

        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException ex) {
            System.err.println("[client] " + ex.getMessage());
            System.err.println(USAGE);
            return 2;
        }
        if (options == null) {
            System.out.println(USAGE);
            return 0;
        }

        if (GraphicsEnvironment.isHeadless()) {
            System.err.println("[client] no graphical display available: the client window needs one.");
            System.err.println("[client] run from a desktop session (DISPLAY must be set),"
                    + " or use X11 forwarding (ssh -X).");
            return 1;
        }

        StreamClient joined;
        try {
            joined = options.isComplete() ? joinFromArgs(options) : joinFromLauncher(options);
        } catch (IOException ex) {
            System.err.println("[client] " + ex.getMessage());
            return 1;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return 1;
        }
        if (joined == null) {
            return 0;
        }

        try (StreamClient client = joined) {
            return runSession(client);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return 1;
        }
    }

    private static StreamClient joinFromArgs(Options options) throws IOException {
        StreamClient client = new StreamClient(options.config, options.fps);
        try {
            connectAndJoin(client, options.config, options.role, options.code);
            return client;
        } catch (IOException | RuntimeException ex) {
            client.close();
            throw ex;
        }
    }

    /**
     * Shows the start screen until the user joins a room successfully.
     * @return the joined client, or null if the user closed the launcher
     */
    private static StreamClient joinFromLauncher(Options options) throws IOException, InterruptedException {
        LauncherWindow launcher;
        try {
            launcher = LauncherWindow.open(
                    options.config.serverHost(), options.config.controlPort(), options.role);
        } catch (Exception ex) {
            throw new IOException("could not open the window: " + describe(ex));
        }
        while (true) {
            LauncherWindow.Choice choice = launcher.awaitChoice();
            if (choice == null) {
                return null;
            }
            NetworkConfig config = new NetworkConfig(choice.host(), choice.port(),
                    options.config.connectTimeoutMs(), options.config.mediaBindPort());
            StreamClient client = new StreamClient(config, options.fps);
            try {
                connectAndJoin(client, config, choice.role(), choice.code());
            } catch (IOException | RuntimeException ex) {
                client.close();
                System.err.println("[client] " + ex.getMessage());
                launcher.showError(ex.getMessage());
                continue;
            }
            if (launcher.isClosedByUser()) {
                client.close();
                return null;
            }
            launcher.close();
            return client;
        }
    }

    /** Connects and claims the role; failures carry a message fit to show the user. */
    private static void connectAndJoin(StreamClient client, NetworkConfig config, ClientRole role, String code)
            throws IOException {
        String server = config.serverHost() + ":" + config.controlPort();
        try {
            client.connect();
        } catch (UnknownHostException ex) {
            throw new IOException("Unknown server address " + config.serverHost() + ".");
        } catch (ConnectException | SocketTimeoutException ex) {
            throw new IOException("Could not reach the server at " + server + ". Is it running?");
        }
        String reply = role == ClientRole.STREAMER ? client.stream(code) : client.watch(code);
        if (reply != null && reply.startsWith("OK ")) {
            return;
        }
        String error = reply == null ? "" : reply.replaceFirst("^ERR\\s*", "");
        String shownCode = code != null ? code : "that code";
        throw new IOException(switch (error.split(" ")[0]) {
            case "UNKNOWN_CODE" -> "No live stream with the code " + shownCode + ".";
            case "CODE_TAKEN" -> "The code " + shownCode + " is already in use. Pick another.";
            case "ROOM_FULL" -> "That room is full.";
            case "BAD_CODE" -> "Room codes are " + StreamCode.describeRule() + ".";
            default -> "The server refused to join: " + reply;
        });
    }

    /** Runs the main window for a joined client until the user quits. */
    private static int runSession(StreamClient client) throws InterruptedException {
        BlockingQueue<UserAction> actions = new LinkedBlockingQueue<>();
        StreamWindow[] opened = new StreamWindow[1];
        Consumer<UserAction> dispatch = action -> {
            if (action.kind().isLocal()) {
                applyAudio(client, opened[0], action);
            } else {
                actions.offer(action);
            }
        };
        StreamWindow window;
        try {
            window = StreamWindow.open(client.role(), client.streamCode(), client.chatId(), dispatch);
        } catch (Exception ex) {
            System.err.println("[client] could not open the window: " + describe(ex));
            return 1;
        }
        opened[0] = window;
        client.setListener(new WindowBridge(window));

        System.out.println("[client] " + (client.role() == ClientRole.STREAMER ? "streaming" : "watching")
                + " code=" + client.streamCode() + " — window opened");
        System.out.println("[client] terminal commands also work: play | pause | mute | unmute | stats"
                + " | chat <msg> | quit"
                + (client.role() == ClientRole.STREAMER
                        ? " | video <file> | screen | stopscreen | text <msg>" : " | volume <0-100>"));

        if (client.role() == ClientRole.VIEWER) {
            actions.offer(UserAction.of(UserAction.Kind.PLAY));
        }
        BufferedReader stdin = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        startStdinPump(stdin, client.role(), dispatch);
        runActionLoop(client, window, actions);
        window.dispose();
        return 0;
    }

    private static String describe(Throwable ex) {
        Throwable root = ex;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.getMessage() != null ? root.getMessage() : root.getClass().getSimpleName();
    }

    /** Terminal lines become actions. EOF just stops reading; the window stays in control. */
    private static void startStdinPump(BufferedReader stdin, ClientRole role, Consumer<UserAction> actions) {
        Thread pump = new Thread(() -> {
            try {
                String line;
                while ((line = stdin.readLine()) != null) {
                    UserAction action = UserAction.parse(line, role);
                    if (action != null) {
                        actions.accept(action);
                    }
                }
            } catch (IOException ignored) {
                // stop reading
            }
        }, "stdin-pump");
        pump.setDaemon(true);
        pump.start();
    }

    /**
     * Runs actions one at a time until the user quits. After the session ends
     * (room closed, server gone) everything but QUIT is ignored, so the window
     * can stay open showing why.
     */
    private static void runActionLoop(StreamClient client, StreamWindow window,
            BlockingQueue<UserAction> actions) throws InterruptedException {
        while (true) {
            UserAction action = actions.take();
            if (action.kind() == UserAction.Kind.QUIT) {
                quit(client);
                return;
            }
            if (client.isEnded()) {
                continue;
            }
            try {
                String reply = perform(client, window, action);
                if (reply != null && reply.startsWith("ERR")) {
                    window.addSystemMessage("Server refused: " + reply.substring(3).trim());
                }
            } catch (IllegalStateException | IllegalArgumentException ex) {
                System.out.println("[client] error: " + ex.getMessage());
                window.addSystemMessage("Error: " + ex.getMessage());
            } catch (IOException ex) {
                if (!client.isEnded()) {
                    System.err.println("[client] " + ex.getMessage());
                    window.addSystemMessage("Error: " + ex.getMessage());
                }
            }
            window.setPlaying(client.state() == SessionState.PLAYING);
        }
    }

    /** @return the server's reply, or null if the action has none */
    private static String perform(StreamClient client, StreamWindow window, UserAction action)
            throws IOException {
        return switch (action.kind()) {
            case PLAY -> client.play();
            case PAUSE -> client.pause();
            case STATS -> {
                client.printStatistics();
                yield null;
            }
            case CHAT -> client.sendChat(action.argument());
            case TEXT -> client.sendText(action.argument());
            case VIDEO -> {
                try {
                    client.video(Path.of(action.argument()));
                } catch (IOException ex) {
                    System.err.println("[video] " + ex.getMessage());
                    window.addSystemMessage("Could not start video: " + ex.getMessage());
                }
                yield null;
            }
            case SCREEN -> {
                try {
                    client.shareScreen();
                } catch (IOException ex) {
                    System.err.println("[screen] " + ex.getMessage());
                    window.addSystemMessage("Could not share screen: " + describe(ex));
                }
                yield null;
            }
            case STOP_SCREEN -> {
                client.stopScreenSharing();
                yield null;
            }
            case QUIT, MUTE, VOLUME -> null;
        };
    }

    /** Mute / volume: local only, so applied straight away on the caller's thread. */
    private static void applyAudio(StreamClient client, StreamWindow window, UserAction action) {
        try {
            if (action.kind() == UserAction.Kind.MUTE) {
                client.setAudioMuted("on".equals(action.argument()));
            } else {
                client.setVolume(ArgParser.parseInt("volume", action.argument(), 0, 100) / 100.0);
            }
            System.out.println("[audio] " + (client.isAudioMuted() ? "muted" : "unmuted")
                    + (client.role() == ClientRole.VIEWER
                            ? ", volume " + Math.round(client.volume() * 100) + "%" : ""));
            if (window != null) {
                window.setAudio(client.isAudioMuted(), client.volume());
            }
        } catch (IllegalArgumentException ex) {
            System.out.println("[client] error: " + ex.getMessage());
            if (window != null) {
                window.addSystemMessage("Error: " + ex.getMessage());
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

    /** Forwards client events to the window. */
    private static final class WindowBridge implements ClientListener {
        private final StreamWindow window;

        WindowBridge(StreamWindow window) {
            this.window = window;
        }

        @Override
        public void onChat(Instant time, String fromId, boolean fromStreamer, String text) {
            window.addChat(time, fromId, fromStreamer, text);
        }

        @Override
        public void onStreamText(Instant time, String text) {
            window.showStreamText(text);
        }

        @Override
        public void onVideoFrame(BufferedImage frame) {
            window.showFrame(frame);
        }

        @Override
        public void onVideoStatus(String status) {
            window.setVideoStatus(status);
        }

        @Override
        public void onScreenSharing(boolean active) {
            window.setScreenSharing(active);
        }

        @Override
        public void onEnded(String message) {
            window.showEnded(message);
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

        /** Enough to join without the launcher: a streamer, or a viewer with a code. */
        boolean isComplete() {
            return role == ClientRole.STREAMER || (role == ClientRole.VIEWER && code != null);
        }

        /**
         * Role and code are optional; whatever is missing is asked for in the launcher.
         * @return null when --help was requested
         */
        static Options parse(String[] args) {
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

            ClientRole role = parser.positional(0).map(Options::parseRole).orElse(null);
            String code = parser.positional(1).map(raw -> StreamCode.parse(raw).orElseThrow(() ->
                    new IllegalArgumentException(
                            "invalid stream code '" + raw + "' (" + StreamCode.describeRule() + ")")))
                    .orElse(null);
            return new Options(role, code, config, fps);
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
