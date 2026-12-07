package com.codex.printcam;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class StreamSettingsTest {
    @Test public void clampHonorsLimits() {
        assertEquals(1, StreamSettings.clamp(-3, 1, 20));
        assertEquals(12, StreamSettings.clamp(12, 1, 20));
        assertEquals(20, StreamSettings.clamp(99, 1, 20));
    }

    @Test public void tailscaleRangeDetectionIsStrict() {
        assertTrue(NetworkUtils.isTailscale("100.64.0.1"));
        assertTrue(NetworkUtils.isTailscale("100.127.255.254"));
        assertFalse(NetworkUtils.isTailscale("100.63.255.255"));
        assertFalse(NetworkUtils.isTailscale("100.128.0.1"));
        assertFalse(NetworkUtils.isTailscale("192.168.1.2"));
    }
}
