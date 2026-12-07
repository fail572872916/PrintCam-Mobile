package com.codex.printcam;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class FrameStoreTest {
    @Test
    public void latestAgeStartsUnavailableAndUpdatesOnPublish() throws Exception {
        FrameStore store = new FrameStore();

        assertEquals(-1, store.latestAgeMs());

        byte[] frame = new byte[] {1, 2, 3};
        store.publish(frame);

        FrameStore.Frame latest = store.latest();
        assertNotNull(latest);
        assertArrayEquals(frame, latest.jpeg);
        assertTrue(latest.version > 0);
        assertTrue(store.latestAgeMs() >= 0);
    }
}
