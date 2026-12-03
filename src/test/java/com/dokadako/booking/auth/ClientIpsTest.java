package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The key login limits and reset caps count a client by. The column it is stored in holds 45 characters, the
 * longest IPv6 text; a longer key would turn a failed login into an uncounted 500.
 */
class ClientIpsTest {

    private static final int COLUMN_LENGTH = 45;

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "203.0.113.7,                             203.0.113.7",
            // IPv6, cut to its /64: the same network written in full and compressed, upper and lower case
            "2001:db8:a:b:1:2:3:4,                    2001:0db8:000a:000b::/64",
            "2001:0DB8:000A:000B:FFFF:FFFF:FFFF:FFFF, 2001:0db8:000a:000b::/64",
            "2001:db8:a:b::1,                         2001:0db8:000a:000b::/64",
            "::1,                                     0000:0000:0000:0000::/64",
            // IPv4 written as IPv6 is the IPv4 client itself
            "::ffff:203.0.113.7,                      203.0.113.7",
            // a link-local address with a numeric zone id, as Java writes the scope of a connection
            "fe80::1%1,                               fe80:0000:0000:0000::/64"})
    void shouldMakeTheKey(String ip, String key) {
        assertThat(ClientIps.key(ip)).as("key of %s", ip).isEqualTo(key);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"2001:db8:a:b:1:2:3:4", "2001:db8:a:b::ffff", "2001:db8:a:b::"})
    void shouldGiveEveryAddressOfOneIpv6NetworkTheSameKey(String ip) {
        assertThat(ClientIps.key(ip)).as("key of %s", ip).isEqualTo(ClientIps.key("2001:db8:a:b::1"));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"2001:db8:a:c::1", "2001:db8:b:b::1", "2001:db9:a:b::1"})
    void shouldGiveAddressesOfOtherIpv6NetworksOtherKeys(String ip) {
        assertThat(ClientIps.key(ip)).as("key of %s", ip).isNotEqualTo(ClientIps.key("2001:db8:a:b::1"));
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"", "not-an-ip", "203.0.113", "1:2", "2001:db8::g", "example.com:80", "fe80::1%no-such-if0"})
    void shouldGiveAnythingThatIsNotAnIpTheSharedKeyUnknown(String notAnIp) {
        assertThat(ClientIps.key(notAnIp)).as("key of \"%s\"", notAnIp).isEqualTo("unknown");
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "203.0.113.7",
            "ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff",
            "0000:0000:0000:0000:0000:ffff:255.255.255.255",
            "fe80::1%2147483647",
            "1234567890123456789012345678901234567890123456789012345678901234567890",
            "1:2:3:4:5:6:7:8:9:10:11:12:13:14:15:16:17:18:19:20:21:22:23:24:25:26:27:28:29:30"})
    void shouldNeverMakeAKeyLongerThanTheColumn(String ip) {
        assertThat(ClientIps.key(ip)).as("key of %s", ip).hasSizeLessThanOrEqualTo(COLUMN_LENGTH);
    }

    /** confirm passes the stored key back in to unblock it; a second pass must not turn it into "unknown". */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"203.0.113.7", "2001:db8:0:7::1", "::ffff:203.0.113.7", "not-an-ip"})
    void shouldKeepAKeyUnchangedWhenItIsPassedInAgain(String ip) {
        String key = ClientIps.key(ip);

        assertThat(ClientIps.key(key)).as("key of the key of %s", ip).isEqualTo(key);
    }

    /** Text that cannot be an IP literal is never handed to InetAddress, which would look it up in DNS. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"g:1", "not:an-ip", "zz::1", "evil.example:80"})
    void shouldGiveTextThatCannotBeAnIpAddressTheUnknownKey(String text) {
        assertThat(ClientIps.key(text)).isEqualTo("unknown");
    }
}
