package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.dokadako.booking.RecordingHostNameResolver;

/**
 * The key login limits and reset caps count a client by. The column it is stored in holds 45 characters, the
 * longest IPv6 text; a longer key would turn a failed login into an uncounted 500.
 */
class ClientIpsTest {

    private static final int COLUMN_LENGTH = 45;

    private static final ClientIpKey UNKNOWN = new ClientIpKey("unknown");

    // --- IPv4 ---

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "203.0.113.7,      203.0.113.7",
            "0.0.0.0,          0.0.0.0",
            "255.255.255.255,  255.255.255.255",
            // written in its plain form, so one address has one key
            "203.0.113.010,    203.0.113.10",
            "203.000.113.10,   203.0.113.10",
            // IPv4 written as IPv6 is the IPv4 client itself
            "::ffff:203.0.113.7, 203.0.113.7"})
    void shouldKeyAnIpv4ClientByItsAddressInPlainForm(String ip, String key) {
        assertThat(ClientIps.key(ip)).as("key of %s", ip).isEqualTo(new ClientIpKey(key));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"256.0.113.7", "203.0.113.999", "203.0.113", "203.0.113.7.1"})
    void shouldGiveAnIpv4AddressThatCannotExistTheUnknownKey(String ip) {
        assertThat(ClientIps.key(ip)).as("key of %s", ip).isEqualTo(UNKNOWN);
    }

    // --- IPv6 ---

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            // cut to its /64: the same network written in full and compressed, upper and lower case
            "2001:db8:a:b:1:2:3:4,                    2001:0db8:000a:000b::/64",
            "2001:0DB8:000A:000B:FFFF:FFFF:FFFF:FFFF, 2001:0db8:000a:000b::/64",
            "2001:db8:a:b::1,                         2001:0db8:000a:000b::/64",
            "::1,                                     0000:0000:0000:0000::/64",
            // a link-local address with a numeric zone id, as Java writes the scope of a connection
            "fe80::1%1,                               fe80:0000:0000:0000::/64"})
    void shouldKeyAnIpv6ClientByItsNetwork(String ip, String key) {
        assertThat(ClientIps.key(ip)).as("key of %s", ip).isEqualTo(new ClientIpKey(key));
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

    // --- anything else ---

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"", "not-an-ip", "1:2", "2001:db8::g", "example.com:80", "fe80::1%no-such-if0"})
    void shouldGiveAnythingThatIsNotAnIpTheSharedUnknownKey(String notAnIp) {
        assertThat(ClientIps.key(notAnIp)).as("key of \"%s\"", notAnIp).isEqualTo(UNKNOWN);
    }

    /**
     * InetAddress parses text starting with a hex digit or ':' as an IP literal; anything else it tries to resolve
     * as a host name, through DNS. Only reachable if the remote address is not an IP (a misconfigured proxy), but then
     * every login would wait for a lookup of a name the client chose.
     */
    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"g:1", "not:an-ip", "zz::1", ".a:b", ".1:2", ".dead:beef"})
    void shouldNeverLookUpTextThatCannotBeAnIpAsAHostName(String text) {
        assertThat(ClientIps.key(text)).as("key of \"%s\"", text).isEqualTo(UNKNOWN);
        assertThat(RecordingHostNameResolver.namesLookedUp()).as("host names looked up").doesNotContain(text);
    }

    @Test
    void shouldSeeEveryHostNameLookUpOfThisTestRun() {
        // given: the check above is only worth something if a lookup would be seen
        String name = "lookup-" + UUID.randomUUID() + ".invalid";

        // when
        assertThatThrownBy(() -> InetAddress.getByName(name)).isInstanceOf(UnknownHostException.class);

        // then
        assertThat(RecordingHostNameResolver.namesLookedUp()).as("host names looked up").contains(name);
    }

    // --- the column ---

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {
            "203.0.113.7",
            "ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff",
            "0000:0000:0000:0000:0000:ffff:255.255.255.255",
            "fe80::1%2147483647",
            "1234567890123456789012345678901234567890123456789012345678901234567890",
            "1:2:3:4:5:6:7:8:9:10:11:12:13:14:15:16:17:18:19:20:21:22:23:24:25:26:27:28:29:30"})
    void shouldNeverMakeAKeyLongerThanTheColumn(String ip) {
        assertThat(ClientIps.key(ip).value()).as("key of %s", ip).hasSizeLessThanOrEqualTo(COLUMN_LENGTH);
    }
}
