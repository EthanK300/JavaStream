package client.media;

import common.protocol.MediaPacket;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;

/** Bounded reassembly. Lost frames expire and never delay newer frames. */
public final class FrameAssembler {
    private final Map<Integer, PartialFrame> frames = new LinkedHashMap<>();
    private long displayed = -1;

    public void reset() {
        frames.clear();
        displayed = -1;
    }

    public byte[] accept(MediaPacket packet) {
        long now = System.nanoTime();
        frames.values().removeIf(frame -> now - frame.created > 500_000_000L);
        if (packet.frame() <= displayed) {
            return null;
        }
        PartialFrame frame = frames.get(packet.frame());
        if (frame == null) {
            if (frames.size() == 4) {
                frames.remove(frames.keySet().iterator().next());
            }
            frame = new PartialFrame(packet.frameLength());
            frames.put(packet.frame(), frame);
        }
        if (frame.data.length != packet.frameLength()) {
            return null;
        }
        System.arraycopy(packet.chunk(), 0, frame.data,
                packet.index() * packet.chunkCapacity(), packet.chunk().length);
        frame.received.set(packet.index());
        if (frame.received.cardinality() != packet.chunksInFrame()) {
            return null;
        }
        displayed = packet.frame();
        frames.keySet().removeIf(id -> id <= displayed);
        return frame.data;
    }

    private static final class PartialFrame {
        final long created = System.nanoTime();
        final byte[] data;
        final BitSet received = new BitSet();

        PartialFrame(int length) {
            data = new byte[length];
        }
    }
}
