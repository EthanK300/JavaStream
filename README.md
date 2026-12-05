# JavaStream

A small live-streaming system in plain Java. A **streamer** opens a room under a
short code and streams a prerecorded video clip to it; **viewers** join with
that code and watch in a window. Everyone in the room can chat, and the
streamer can also push text announcements.

Control traffic (joining, play/pause, chat) uses TCP. Video and audio use UDP.
The streamer sends JPEG frames and 48 kHz mono PCM audio to the server, which
relays them to every playing viewer in the room. Viewers buffer media briefly
and time the pictures against audio playback. Clips without audio also work.
Video targets 30 FPS at 640 pixels wide. Packets are paced across each frame's
time slot, and overdue video frames are skipped so the sender can catch up.

## Requirements

| What | Needed by | Check with |
|---|---|---|
| JDK 17 or newer | everyone | `java -version`, `javac -version` |
| `make` | building | `make --version` |
| `ffmpeg` on `PATH` | streamers (to decode video) | `ffmpeg -version` |
| A graphical display | viewers (video window) | `echo $DISPLAY` is non-empty |

## Build

```bash
make            # builds out/server and out/client
make clean      # removes build output
```

## Run

Start the pieces in this order, each in its own terminal: server, streamer,
then viewers.

### 1. Server

```bash
make run-server
# or with options:
make run-server ARGS="--port 8554 --media-port 5004 --max-viewers 32"
```

| Option | Default | Meaning |
|---|---|---|
| `--bind HOST` | `0.0.0.0` | Address to listen on |
| `--port PORT` | `8554` | TCP control port |
| `--media-port PORT` | `5004` | UDP media port |
| `--max-viewers N` | `32` | Viewers allowed per room |

Stop it with Ctrl-C. Every connected client is told the server is shutting
down and exits.

### 2. Streamer

```bash
make run-client ARGS="streamer MYROOM"
# leave out the code to get a random one:
make run-client ARGS="streamer"
```

Streamer commands:

| Command | Effect |
|---|---|
| `video <file>` | Stream a video file with its audio (any format ffmpeg reads). Starting another replaces the current one. |
| `text <message>` | Send a stream text line to viewers who are playing |
| `pause` / `play` | Pause / resume video, audio and stream text |
| `chat <message>` | Send to room chat (needed only if the message starts with a command word) |
| `quit` | End the stream; the room closes and all viewers are disconnected |
| `stats` | Show target/actual FPS, media payload Mbps, skipped frames and packet count |
| anything else | Sent to room chat |

### 3. Viewer

```bash
make run-client ARGS="viewer MYROOM"
```

A video window opens. Type `play` in the terminal to start receiving.

| Command | Effect |
|---|---|
| `play` / `pause` | Start / pause video, audio and stream text (chat keeps working while paused) |
| `chat <message>` | Send to room chat (needed only if the message starts with a command word) |
| `quit` | Leave the room and exit. Closing the video window does the same. |
| `stats` | Show average display FPS, incomplete/dropped frames, audio skips and timing difference |
| anything else | Sent to room chat |

### Client options

```
client.ClientMain [streamer|viewer] [CODE] [--host HOST] [--port PORT] [--media-port PORT] [--fps 15|30]
```

| Option | Default | Meaning |
|---|---|---|
| `streamer` / `viewer` | prompted | Role |
| `CODE` | prompted (streamers may leave blank) | Room code: 4-16 letters/digits, case-insensitive |
| `--host HOST` | `127.0.0.1` | Server address |
| `--port PORT` | `8554` | Server TCP control port |
| `--media-port PORT` | random | Local UDP port for video. Pin it if a firewall needs a fixed port. |
| `--fps 15\|30` | `30` | Streamer's target video frame rate. Use `15` for a lower-bandwidth stream. |

Type `stats` in either client while streaming to compare performance.
Frame rates are averages for the current clip, including startup buffering and
excluding local pauses. Mbps measures audio/video payload, excluding network
headers. Incomplete frames count pictures for which some chunks arrived but
reassembly failed. Display counts measure submissions to the video window.
The 30 FPS setting needs more bandwidth and encoding/decoding work than 15 FPS.

You can also run without make: `java -cp out/client client.ClientMain viewer MYROOM`
(and `java -cp out/server server.ServerMain` for the server).

## Running across machines

- Start the server with the default `--bind 0.0.0.0`, then give clients
  `--host <server-ip>`.
- The server machine must allow incoming **TCP 8554** and **UDP 5004**.
- Viewers must allow incoming UDP on their media port. Use `--media-port` to
  pin it so you can open it in the firewall.
- Works on a LAN. It does **not** work through NAT (e.g. across home routers):
  clients register their local UDP port, which the router rewrites.

## Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `no graphical display available` | Viewers need a desktop session. Over SSH use `ssh -X`. |
| `Connection refused` | Server isn't running, or wrong `--host`/`--port`. |
| `ERR UNKNOWN_CODE` | No open room with that code. Codes are case-insensitive. |
| `ERR CODE_TAKEN` | Another streamer is using that code; pick another. |
| `ERR ROOM_FULL` | Room has `--max-viewers` viewers already. |
| `[video] ... Cannot run program "ffmpeg"` | Install ffmpeg and make sure it's on `PATH`. |
| Window opens but stays black | Type `play` in the viewer terminal, and make sure the streamer has run `video <file>`. On another machine, check firewalls (see above). |

## Project layout

```
src/common/   shared by client and server: protocol, packet format, arg parsing, sockets
src/server/   server: accepts clients, manages rooms, relays UDP video
src/client/   client: CLI, control connection, video sender / receiver / window
```

### Protocol summary

TCP control lines (client → server): `STREAM <code>`, `WATCH <code>`,
`SETUP <udpPort>`, `PLAY`, `PAUSE`, `TEXT <msg>`, `CHAT <msg>`, `TEARDOWN`.
Replies start with `OK` or `ERR`. Server pushes: `MSG` (stream text),
`CHATMSG` (chat), `END reason=STREAMER_LEFT|SERVER_SHUTDOWN`.

UDP media packets carry the room code, frame number, chunk index, and frame
length. Version 3 also carries an audio/video type, clip UUID, and media position
for synchronized playback. Version 2 video-only packets remain supported
(see `src/common/protocol/MediaPacket.java`). The
server only relays a packet if its source address matches the streamer's
`SETUP` registration **and** its room code matches that streamer's room.
