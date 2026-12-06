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
Windows streamers can also share their live desktop and computer output sound.

## Requirements

| What | Needed by | Check with |
|---|---|---|
| JDK 17 or newer | everyone | `java -version`, `javac -version` |
| `make` | building | `make --version` |
| `ffmpeg` on `PATH` | streamers (to decode video) | `ffmpeg -version` |
| A graphical display | every client (streamer and viewer windows) | `echo $DISPLAY` is non-empty |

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

### The start screen

```bash
make run-client
```

With no arguments the client opens a start screen with two choices:

- **Start streaming:** optionally type a room code (blank picks a random
  one), then click **Go live**.
- **Watch a stream:** type the code the streamer shared, then click **Watch**
  (or press Enter).

The **Server** row under them sets the server address and port (default
`127.0.0.1:8554`). If joining fails (no server, unknown code, code taken,
room full), the reason appears in red and you can fix it and try again.
Closing the start screen exits.

Command-line arguments are optional shortcuts that skip the start screen (see
the streamer and viewer sections below). Running `viewer` without a code
opens the start screen with the **Watch** box ready; `--host`/`--port`
prefill the Server row.

### The client window

Both streamers and viewers get the same Twitch-style window:

- **Top left:** the video. Viewers see the relayed stream; the streamer sees a
  preview of what they are sending.
- **Under the video:** room code, role, status (`● LIVE`, `PAUSED`,
  `OFFLINE`), the latest announcement, and the controls.
- **Right:** room chat. The streamer's messages carry a `STREAMER` badge and
  your own are marked `(you)`. Type in the box at the bottom and press Enter.

Closing the window leaves the room and exits (the streamer is asked to confirm,
since it ends the stream for everyone). When a stream ends, the window stays
open showing why until you close it.

### 2. Streamer

Use **Start streaming** on the start screen, or skip it:

```bash
make run-client ARGS="streamer MYROOM"
# leave out the code to get a random one:
make run-client ARGS="streamer"
```

| Window control | Effect |
|---|---|
| **Stream video…** | Pick a video file (any format ffmpeg reads) and go live with its video and audio. Picking another replaces the current one. |
| **Share screen + sound** | Share the Windows desktop and the default speaker/headphone output. Replaces the current video file. |
| **Stop sharing** | Stop desktop and sound capture while keeping the room and chat open. |
| **Pause** / **Play** | Pause / resume video, audio and stream text |
| **End stream** | Close the room; all viewers are disconnected |
| **Mute audio** / **Unmute audio** | Send silence instead of the clip's audio. The video keeps playing in sync. |
| **Send to viewers** box | Send an announcement (stream text) to viewers who are playing |
| Chat box | Send to room chat |

The streamer's window shows a video preview but doesn't play the audio
locally.

### Live desktop sharing on Windows

Click **Share screen + sound** in the streamer window. Viewers receive the
desktop and computer audio through the same room. **Stream video…** switches
back to a file.

Live capture uses FFmpeg's Windows desktop capture and WASAPI loopback for
the default output device. Windows PowerShell compiles the small bundled
audio bridge at startup, so starting or resuming can take a moment.
All sound on that output, including game audio, music and notifications, is
shared. Changing the default output device requires stopping and restarting
sharing.

Streamer **Pause** stops capture. **Play** starts a fresh capture of the current
desktop. Viewer pause resumes at the current live point. Pending live video is
bounded to the latest frame, so a slow sender does not queue old screen images.
**Stop sharing** stops capture until **Share screen + sound** is clicked again.

Live capture currently requires a Windows streamer. Viewers can use the other
supported desktop platforms. For games whose exclusive fullscreen rendering
produces a black capture, use windowed or borderless mode.

### 3. Viewer

Use **Watch a stream** on the start screen, or skip it:

```bash
make run-client ARGS="viewer MYROOM"
```

Playback starts automatically when you join; the video appears as soon as
the streamer has picked one.

| Window control | Effect |
|---|---|
| **Pause** / **Play** | Pause / resume video, audio and announcements (chat keeps working while paused) |
| **Leave** | Leave the room and exit |
| **Mute** / **Unmute** | Silence playback on this machine only |
| **Volume** slider | Playback volume on this machine (0-100%). Moving it also unmutes. |
| Chat box | Send to room chat |

### Terminal commands

The terminal that started the client also accepts commands, which is handy for
scripting tests:

| Command | Who | Effect |
|---|---|---|
| `play` / `pause` | both | Same as the buttons |
| `mute` / `unmute` | both | Same as the mute button |
| `volume <0-100>` | viewer | Same as the volume slider |
| `video <file>` | streamer | Same as **Stream video…** |
| `screen` | streamer | Start live desktop and computer-sound sharing on Windows |
| `stopscreen` | streamer | Stop live capture and keep the room open |
| `text <message>` | streamer | Same as **Send to viewers** |
| `chat <message>` | both | Send to chat (needed only if the message starts with a command word) |
| `quit` | both | Same as closing the window |
| `stats` | both | Show frame rates, media payload Mbps, dropped frames and audio timing |
| anything else | both | Sent to room chat |

### Client options

```
client.ClientMain [streamer|viewer] [CODE] [--host HOST] [--port PORT] [--media-port PORT] [--fps 15|30]
```

| Option | Default | Meaning |
|---|---|---|
| `streamer` / `viewer` | start screen | Role |
| `CODE` | random for streamers; start screen for viewers | Room code: 4-16 letters/digits, case-insensitive |
| `--host HOST` | `127.0.0.1` | Server address (also prefills the start screen) |
| `--port PORT` | `8554` | Server TCP control port (also prefills the start screen) |
| `--media-port PORT` | random | Local UDP port for video. Pin it if a firewall needs a fixed port. |
| `--fps 15\|30` | `30` | Streamer's target video frame rate. Use `15` for a lower-bandwidth stream. |

Type `stats` in the terminal while streaming to compare performance.
Frame rates are averages for the current clip, including startup buffering and
excluding local pauses. Mbps measures audio/video payload, excluding network
headers. Incomplete frames count pictures for which some chunks arrived but
reassembly failed. Display counts measure submissions to the video window.
The 30 FPS setting needs more bandwidth and encoding/decoding work than 15 FPS.
If the viewer's sound-device clock stalls or falls far behind incoming pictures,
video switches to local timing instead of waiting indefinitely. It returns to
audio synchronization when the clock catches up. The viewer logs the switch,
and `stats` reports `clockFallbacks`. Audio and video can temporarily drift
apart while the sound-device clock is unhealthy.

You can also run without make: `java -cp out/client client.ClientMain viewer MYROOM`
(and `java -cp out/server server.ServerMain` for the server).

## Running across machines (same network)

All machines must be on the same local network (same Wi-Fi or LAN). Clients
connect to the **server**, not to the streamer; the server matches viewers to
rooms by code. The server and streamer can run on the same machine.

**1. On the server machine, find its LAN IP:**

```bash
ip -4 addr        # Linux: use the Wi-Fi/Ethernet address, e.g. 192.168.1.42 (not 127.0.0.1)
ipconfig          # Windows: "IPv4 Address"
ipconfig getifaddr en0   # macOS
```

**2. On the server machine, allow the server ports** (TCP 8554 control, UDP
5004 video). With ufw, if it's enabled:

```bash
sudo ufw allow 8554/tcp
sudo ufw allow 5004/udp
```

**3. Start the server** as usual (it listens on all interfaces by default):

```bash
make run-server
```

**4. On every other machine, point the client at the server IP.** On the
start screen, type the IP into the **Server** box. Viewers should also pin
their UDP port, because the server sends them video unprompted and their
firewall must let it in. That needs the command line (the start screen
still opens if you leave out the role or code):

```bash
make run-client ARGS="viewer MYROOM --host 192.168.1.42 --media-port 6000"
make run-client ARGS="streamer MYROOM --host 192.168.1.42"
```

**5. On each viewer machine, allow incoming UDP on that port:**

```bash
sudo ufw allow 6000/udp        # Linux with ufw
```

On Windows, click "Allow" when the firewall asks about Java (tick "Private
networks"); on macOS, click "Allow" on the incoming-connections prompt.

If chat works but no video arrives, the viewer's UDP port is being blocked
(step 5). If nothing connects at all, check the IP, the server's firewall
(step 2), and that the network doesn't isolate devices from each other (some
guest/campus Wi-Fi does).

Different networks (across the internet) are **not supported**: home routers
rewrite the UDP port clients register with the server, so video can't get
through.

## Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `no graphical display available` / `could not open the window` | The client needs a desktop session. Over SSH use `ssh -X`. |
| `Could not reach the server at …` | Server isn't running, or wrong host/port. |
| `No live stream with the code …` | No open room with that code. Codes are case-insensitive. |
| `The code … is already in use` | Another streamer is using that code; pick another. |
| `That room is full` | Room has `--max-viewers` viewers already. |
| `[video] ... Cannot run program "ffmpeg"` | Install ffmpeg and make sure it's on `PATH`. |
| Viewer video stays black | Make sure the streamer has picked a video and isn't paused. If chat works but video doesn't on another machine, the viewer's UDP port is blocked (see "Running across machines", step 5). |
| No sound on the viewer | Check the viewer isn't muted or at 0% volume, and the streamer hasn't clicked **Mute audio**. `[audio] output unavailable` in the viewer's terminal means Java couldn't open a sound device. On some Linux setups the default device rejects mono, so the viewer automatically upmixes to stereo (`playback ready (48 kHz stereo upmix)`). Clips with no audio track print `[audio] no audio available` on the streamer. |
| Remote client: `Connection refused` / timeout | Wrong server IP, server firewall blocking TCP 8554, or the Wi-Fi isolates devices. |

## Project layout

```
src/common/   shared by client and server: protocol, packet format, arg parsing, sockets
src/server/   server: accepts clients, manages rooms, relays UDP video and audio
src/client/   client: control connection, media sender / synced playback, terminal commands
src/client/ui Swing UI: start screen (LauncherWindow), stream window (video, details/controls, chat)
```

### Protocol summary

TCP control lines (client → server): `STREAM <code>`, `WATCH <code>`,
`SETUP <udpPort>`, `PLAY`, `PAUSE`, `TEXT <msg>`, `CHAT <msg>`, `TEARDOWN`.
Replies start with `OK` or `ERR`. Server pushes: `MSG` (stream text),
`CHATMSG <time> <chatId> <STREAMER|VIEWER> <text>` (chat),
`END reason=STREAMER_LEFT|SERVER_SHUTDOWN`.

UDP media packets carry the room code, frame number, chunk index, and frame
length. Version 3 also carries an audio/video type, clip UUID, and media position
for synchronized playback. Version 2 video-only packets remain supported
(see `src/common/protocol/MediaPacket.java`). The
server only relays a packet if its source address matches the streamer's
`SETUP` registration **and** its room code matches that streamer's room.

## Not implemented yet

Known gaps, roughly in priority order:

- **Internet / different networks:** no NAT traversal; video only works on
  the same LAN (see above).
- **Dead clients:** a client that vanishes without closing its TCP
  connection (crash, cable pulled) isn't detected; there are no heartbeats or
  timeouts.
- **Chat names:** everyone is shown by an 8-character ID from their
  session; there's no way to pick a name.
- **Viewer count:** the server doesn't push how many people are watching.
- **Stronger media authentication:** relaying trusts the streamer's source
  address plus room code. Someone on the same LAN who can spoof that address
  could inject video; a per-session token in each packet would close that.
- **Pinned UDP port from the start screen:** `--media-port` is
  command-line only.
- **Live audio input:** audio comes only from the clip's soundtrack
  (48 kHz mono); there's no microphone capture or local monitoring for the
  streamer.
