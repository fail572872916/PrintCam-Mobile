package com.codex.printcam;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;

public final class NetworkUtils {
    public static final class Address {
        public final String label;
        public final String host;

        Address(String label, String host) {
            this.label = label;
            this.host = host;
        }
    }

    private NetworkUtils() {}

    public static List<Address> ipv4Addresses() {
        List<Address> result = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) return result;
            for (NetworkInterface networkInterface : Collections.list(interfaces)) {
                if (!networkInterface.isUp() || networkInterface.isLoopback()) continue;
                String interfaceName = networkInterface.getName().toLowerCase();
                boolean usefulInterface = interfaceName.contains("wlan")
                        || interfaceName.startsWith("eth")
                        || interfaceName.startsWith("tun")
                        || interfaceName.contains("tailscale")
                        || interfaceName.contains("vpn");
                if (!usefulInterface) continue;
                for (InetAddress address : Collections.list(networkInterface.getInetAddresses())) {
                    if (!(address instanceof Inet4Address) || address.isLoopbackAddress()) continue;
                    String host = address.getHostAddress();
                    String label;
                    if (isTailscale(host) || networkInterface.getName().startsWith("tun")) {
                        label = "Tailscale/VPN";
                    } else if (host.startsWith("192.168.") || host.startsWith("10.") || host.startsWith("172.")) {
                        label = "局域网";
                    } else {
                        label = networkInterface.getName();
                    }
                    result.add(new Address(label, host));
                }
            }
            result.sort(Comparator.comparingInt(NetworkUtils::priority)
                    .thenComparing(item -> item.host));
        } catch (Exception ignored) {
        }
        return result;
    }

    private static int priority(Address address) {
        if ("局域网".equals(address.label)) return 0;
        if ("Tailscale/VPN".equals(address.label)) return 1;
        return 2;
    }

    static boolean isTailscale(String ip) {
        String[] parts = ip.split("\\.");
        if (parts.length != 4) return false;
        try {
            int first = Integer.parseInt(parts[0]);
            int second = Integer.parseInt(parts[1]);
            return first == 100 && second >= 64 && second <= 127;
        } catch (NumberFormatException error) {
            return false;
        }
    }
}
