package client;

import java.awt.image.BufferedImage;
import java.time.Instant;

/**
 * Events from a {@link StreamClient}. Called from the client's network
 * threads, never the Swing thread; implementations must hand off UI work.
 */
public interface ClientListener {

    /** A room chat message, from anyone including this client. */
    default void onChat(Instant time, String fromId, boolean fromStreamer, String text) {}

    /** A stream text line from the streamer (viewers only, while playing). */
    default void onStreamText(Instant time, String text) {}

    /** A decoded video frame: relayed video for viewers, local preview for streamers. */
    default void onVideoFrame(BufferedImage frame) {}

    /** The streamer's current clip changed state, e.g. finished or failed. */
    default void onVideoStatus(String status) {}

    /** A screen capture source was started or stopped on this streamer. */
    default void onScreenSharing(boolean active) {}

    /** The session is over: room closed, server shut down, or connection lost. */
    default void onEnded(String message) {}
}
