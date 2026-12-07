package com.codex.printcam;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class LanAccessTest {
    @Test public void permitsOnlyMatchingPrivateIpv4Subnets() {
        assertTrue(LanAccess.samePrivateSubnet("192.168.2.25", "192.168.2.10", 24));
        assertTrue(LanAccess.samePrivateSubnet("10.2.4.5", "10.2.7.8", 16));
        assertFalse(LanAccess.samePrivateSubnet("192.168.3.25", "192.168.2.10", 24));
        assertFalse(LanAccess.samePrivateSubnet("100.100.1.2", "100.100.1.1", 24));
        assertFalse(LanAccess.samePrivateSubnet("8.8.8.8", "8.8.8.9", 24));
        assertFalse(LanAccess.samePrivateSubnet("10.2.4.5", "10.2.7.8", 8));
        assertFalse(LanAccess.samePrivateSubnet("localhost", "192.168.2.10", 24));
        assertFalse(LanAccess.samePrivateSubnet("192.168.02.25", "192.168.2.10", 24));
        assertFalse(LanAccess.samePrivateSubnet("::1", "192.168.2.10", 24));
    }
}
