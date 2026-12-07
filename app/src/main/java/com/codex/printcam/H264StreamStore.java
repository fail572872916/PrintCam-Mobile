package com.codex.printcam;

import android.media.MediaCodec;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

final class H264StreamStore {
    static final class Packet {
        final byte[] data;
        final int flags;
        final long presentationTimeUs;
        final long createdAtMs;

        Packet(byte[] data, int flags, long presentationTimeUs, long createdAtMs) {
            this.data = data;
            this.flags = flags;
            this.presentationTimeUs = presentationTimeUs;
            this.createdAtMs = createdAtMs;
        }
    }

    final class Session implements AutoCloseable {
        private final ArrayBlockingQueue<Packet> queue = new ArrayBlockingQueue<>(8);
        private volatile boolean closed;
        private boolean waitingForKeyFrame = true;

        private void offer(Packet packet) {
            if (closed) return;
            boolean keyFrame = (packet.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
            if (waitingForKeyFrame && !keyFrame) return;
            if (keyFrame) {
                waitingForKeyFrame = false;
                Packet config = configPacket();
                if (config != null) queue.offer(config);
            }
            if (!queue.offer(packet)) {
                droppedPackets.incrementAndGet();
                queue.clear();
                waitingForKeyFrame = true;
                if (keyFrame) {
                    waitingForKeyFrame = false;
                    Packet config = configPacket();
                    if (config != null) queue.offer(config);
                    queue.offer(packet);
                }
            }
        }

        Packet next() throws IOException {
            while (!closed) {
                try {
                    Packet packet = queue.poll(5, TimeUnit.SECONDS);
                    if (packet != null) return packet;
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException("H.264 stream interrupted", error);
                }
            }
            throw new IOException("H.264 stream closed");
        }

        @Override public void close() {
            closed = true;
            sessions.remove(this);
            queue.clear();
        }
    }

    private final CopyOnWriteArrayList<Session> sessions = new CopyOnWriteArrayList<>();
    private volatile byte[] codecConfig;
    private volatile long lastPacketAt;
    private volatile int width = 1280;
    private volatile int height = 720;
    private final AtomicLong droppedPackets = new AtomicLong();

    Session openSession() {
        Session session = new Session();
        sessions.add(session);
        return session;
    }

    void publishCodecConfig(byte[] first, byte[] second) {
        int firstLength = first == null ? 0 : first.length;
        int secondLength = second == null ? 0 : second.length;
        byte[] merged = new byte[firstLength + secondLength];
        if (firstLength > 0) System.arraycopy(first, 0, merged, 0, firstLength);
        if (secondLength > 0) System.arraycopy(second, 0, merged, firstLength, secondLength);
        codecConfig = merged.length == 0 ? null : merged;
    }

    void publish(byte[] data, int flags, long presentationTimeUs) {
        if (data == null || data.length == 0) return;
        lastPacketAt = System.currentTimeMillis();
        Packet packet = new Packet(Arrays.copyOf(data, data.length), flags,
                presentationTimeUs, lastPacketAt);
        for (Session session : sessions) session.offer(packet);
    }

    void setVideoFormat(int width, int height) {
        this.width = width;
        this.height = height;
    }

    int width() { return width; }
    int height() { return height; }
    int activeSessions() { return sessions.size(); }
    long droppedPackets() { return droppedPackets.get(); }

    long lastPacketAt() {
        return lastPacketAt;
    }

    private Packet configPacket() {
        byte[] config = codecConfig;
        return config == null ? null : new Packet(Arrays.copyOf(config, config.length),
                MediaCodec.BUFFER_FLAG_CODEC_CONFIG, 0L, System.currentTimeMillis());
    }
}
