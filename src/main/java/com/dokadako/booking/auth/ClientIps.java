package com.dokadako.booking.auth;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the client's IP address, as the servlet container reports it, into the key that login limits and reset
 * caps count by.
 * <ul>
 *   <li>IPv4 is written in its plain form, so "203.0.113.010" and "203.0.113.10" are one key.</li>
 *   <li>IPv6 is cut to its /64 prefix: one client usually controls a whole /64 and could otherwise use a new
 *       address for every request.</li>
 *   <li>IPv4 written as IPv6 ({@code ::ffff:1.2.3.4}) becomes plain IPv4, so one client has one key.</li>
 *   <li>Anything else shares the key "unknown" rather than failing.</li>
 * </ul>
 */
final class ClientIps {

    private static final ClientIpKey UNKNOWN = new ClientIpKey("unknown");
    private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})");
    /**
     * Text that can only be an IPv6 literal: it starts with a hex digit or ':' and holds nothing but hex digits,
     * ':', '.' and an optional %zone id. InetAddress parses such text and never sends it to DNS; text starting with
     * anything else it would try to resolve as a host name.
     */
    private static final Pattern IPV6_LITERAL = Pattern.compile("[0-9A-Fa-f:][0-9A-Fa-f:.]*(%[0-9A-Za-z_.-]+)?");

    private ClientIps() {
    }

    static ClientIpKey key(String clientIp) {
        Matcher ipv4 = IPV4.matcher(clientIp);
        if (ipv4.matches()) {
            return ipv4Key(ipv4);
        }
        if (clientIp.contains(":") && IPV6_LITERAL.matcher(clientIp).matches()) {
            try {
                InetAddress address = InetAddress.getByName(clientIp);
                return address instanceof Inet4Address
                        ? new ClientIpKey(address.getHostAddress())
                        : new ClientIpKey(ipv6Prefix64(address.getAddress()));
            } catch (UnknownHostException notAnIpAddress) {
                return UNKNOWN;
            }
        }
        return UNKNOWN;
    }

    private static ClientIpKey ipv4Key(Matcher ipv4) {
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            octets[i] = Integer.parseInt(ipv4.group(i + 1));
            if (octets[i] > 255) {
                return UNKNOWN;
            }
        }
        return new ClientIpKey("%d.%d.%d.%d".formatted(octets[0], octets[1], octets[2], octets[3]));
    }

    private static String ipv6Prefix64(byte[] bytes) {
        HexFormat hex = HexFormat.of();
        return "%s:%s:%s:%s::/64".formatted(
                hex.formatHex(bytes, 0, 2), hex.formatHex(bytes, 2, 4),
                hex.formatHex(bytes, 4, 6), hex.formatHex(bytes, 6, 8));
    }
}
