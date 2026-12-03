package com.dokadako.booking.auth;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * Turns the client's IP address into the key that login limits and reset email caps count by.
 * <ul>
 *   <li>IPv4 is used as it is.</li>
 *   <li>IPv6 is cut to its /64 prefix: one client usually controls a whole /64 and could otherwise use a new
 *       address for every request.</li>
 *   <li>IPv4 written as IPv6 ({@code ::ffff:1.2.3.4}) becomes plain IPv4, so one client has one key.</li>
 * </ul>
 */
final class ClientIps {

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

    private ClientIps() {
    }

    static String key(String ip) {
        if (IPV4.matcher(ip).matches()) {
            return ip;
        }
        if (ip.contains(":")) {
            try {
                // Text with ':' is parsed as an IPv6 literal, never looked up in DNS.
                InetAddress address = InetAddress.getByName(ip);
                if (address instanceof Inet4Address) {
                    return address.getHostAddress();
                }
                return ipv6Prefix64(address.getAddress());
            } catch (UnknownHostException notAnIpAddress) {
                // falls through
            }
        }
        // The servlet container always gives an IP address; anything else shares one key rather than failing.
        return "unknown";
    }

    private static String ipv6Prefix64(byte[] bytes) {
        HexFormat hex = HexFormat.of();
        return "%s:%s:%s:%s::/64".formatted(
                hex.formatHex(bytes, 0, 2), hex.formatHex(bytes, 2, 4),
                hex.formatHex(bytes, 4, 6), hex.formatHex(bytes, 6, 8));
    }
}
