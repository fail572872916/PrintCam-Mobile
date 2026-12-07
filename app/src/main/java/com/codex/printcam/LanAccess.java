package com.codex.printcam;

/** Conservative IPv4-only direct LAN matching. Never resolves names or trusts proxy headers. */
final class LanAccess {
    private LanAccess() {}

    static boolean samePrivateSubnet(String peer, String local, int prefix) {
        byte[] a = ipv4(peer), b = ipv4(local);
        if (a == null || b == null || prefix < 16 || prefix > 30 || !isPrivate(a) || !isPrivate(b)) return false;
        int mask = (int) (0xffffffffL << (32 - prefix));
        return (number(a) & mask) == (number(b) & mask);
    }

    private static boolean isPrivate(byte[] ip) {
        int first = ip[0] & 255, second = ip[1] & 255;
        return first == 10 || (first == 172 && second >= 16 && second <= 31)
                || (first == 192 && second == 168);
    }

    private static int number(byte[] ip) {
        return ((ip[0] & 255) << 24) | ((ip[1] & 255) << 16) | ((ip[2] & 255) << 8) | (ip[3] & 255);
    }

    private static byte[] ipv4(String value) {
        if (value == null) return null;
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) return null;
        byte[] result = new byte[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.length() < 1 || p.length() > 3 || (p.length() > 1 && p.charAt(0) == '0')) return null;
            int n = 0;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') return null;
                n = n * 10 + c - '0';
            }
            if (n > 255) return null;
            result[i] = (byte) n;
        }
        return result;
    }
}
