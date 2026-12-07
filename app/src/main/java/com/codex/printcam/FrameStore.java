package com.codex.printcam;

import java.util.concurrent.TimeUnit;

public final class FrameStore {
    public static final class Frame {
        public final byte[] jpeg;
        public final long version;

        Frame(byte[] jpeg, long version) {
            this.jpeg = jpeg;
            this.version = version;
        }
    }

    private byte[] latest;
    private long version;
    private long publishedAtNs;

    public synchronized void publish(byte[] jpeg) {
        latest = jpeg;
        publishedAtNs = System.nanoTime();
        version++;
        notifyAll();
    }

    public synchronized long latestAgeMs() {
        return latest == null ? -1 : TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - publishedAtNs);
    }

    public synchronized void clear() {
        latest = null;
        publishedAtNs = 0;
        notifyAll();
    }

    public synchronized Frame latest() {
        return latest == null ? null : new Frame(latest, version);
    }

    public synchronized Frame awaitAfter(long previousVersion, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while ((latest == null || version <= previousVersion) && timeoutMs > 0) {
            wait(timeoutMs);
            timeoutMs = deadline - System.currentTimeMillis();
        }
        return latest == null ? null : new Frame(latest, version);
    }
}
