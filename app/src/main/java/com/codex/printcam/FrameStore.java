package com.codex.printcam;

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

    public synchronized void publish(byte[] jpeg) {
        latest = jpeg;
        version++;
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
