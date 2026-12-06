package com.commafinder;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class NetworkUtils {

    static final int FIRST_HOST = 1;
    static final int LAST_HOST = 254;

    private NetworkUtils() {}

    static LinkedHashMap<String, String> getLocalIpv4Addresses(String wifiSsid) throws SocketException {
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        for (NetworkInterface networkInterface
                : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (networkInterface.isLoopback() || !networkInterface.isUp()) continue;

            String interfaceName = networkInterface.getName().toLowerCase(Locale.ROOT);
            for (InetAddress address : Collections.list(networkInterface.getInetAddresses())) {
                String ip = address.getHostAddress();
                if (ip == null || address.isLoopbackAddress() || ip.contains(":")) continue;
                if (isPrivateIpv4(ip)) {
                    String label = networkLabel(interfaceName, ip, wifiSsid);
                    if (!isLocalSearchNetwork(result.get(ip))) result.put(ip, label);
                }
            }
        }
        return result;
    }

    static List<String> getScannableSubnets(Map<String, String> addresses) {
        List<String> result = new ArrayList<>();
        for (var entry : addresses.entrySet()) {
            if (!isLocalSearchNetwork(entry.getValue())) continue;
            String subnet = subnetOf(entry.getKey());
            if (subnet != null && !result.contains(subnet)) result.add(subnet);
        }
        Collections.sort(result);
        return result;
    }

    static boolean isLocalSearchNetwork(String label) {
        return label != null && !"VPN".equals(label) && !"데이터".equals(label);
    }

    static String networkLabel(String interfaceName, String ip, String wifiSsid) {
        String name = interfaceName.toLowerCase(Locale.ROOT);
        if (name.contains("tun") || name.contains("tap")) {
            return "VPN";
        }
        if (name.contains("rmnet") || name.contains("ccmni")
                || name.contains("pdp") || name.contains("cellular")) {
            return "데이터";
        }
        if (ip.startsWith("172.20.10.")) return "iPhone 핫스팟";
        if (ip.startsWith("192.168.43.")) return "안드로이드 핫스팟";
        if (name.contains("swlan") || name.contains("ap0")) return "핫스팟";
        if (name.contains("rndis") || name.contains("usb")) return "USB테더링";
        if (name.contains("wlan")) return "Wi-Fi" + wifiSsid;
        if (ip.startsWith("10.")) return "모바일데이터/핫스팟";
        return "기타";
    }

    static String subnetOf(String ip) {
        int[] octets = parseIpv4(ip);
        if (octets == null) return null;
        return octets[0] + "." + octets[1] + "." + octets[2];
    }

    static boolean isPrivateIpv4(String ip) {
        int[] octets = parseIpv4(ip);
        if (octets == null) return false;
        return octets[0] == 10
                || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31)
                || (octets[0] == 192 && octets[1] == 168);
    }

    static boolean isPortOpen(String ip, int port, int timeoutMs) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(ip, port), timeoutMs);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static int[] parseIpv4(String ip) {
        if (ip == null) return null;
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) return null;

        int[] result = new int[4];
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3
                    || (part.length() > 1 && part.charAt(0) == '0')) return null;
            int value = 0;
            for (int j = 0; j < part.length(); j++) {
                char digit = part.charAt(j);
                if (digit < '0' || digit > '9') return null;
                value = value * 10 + digit - '0';
            }
            if (value > 255) return null;
            result[i] = value;
        }
        return result;
    }
}
