package com.dokadako.booking;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.spi.InetAddressResolver;
import java.net.spi.InetAddressResolverProvider;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

/**
 * Records every host name this test run asks Java to resolve, so a test can show that some text was never sent to
 * DNS (see ClientIpsTest). Installed for the whole test run through
 * META-INF/services/java.net.spi.InetAddressResolverProvider; it hands every lookup on to Java's own resolver, so
 * nothing else changes.
 */
public class RecordingHostNameResolver extends InetAddressResolverProvider {

    private static final List<String> NAMES_LOOKED_UP = new CopyOnWriteArrayList<>();

    /** Every host name looked up so far in this test run. */
    public static List<String> namesLookedUp() {
        return List.copyOf(NAMES_LOOKED_UP);
    }

    @Override
    public InetAddressResolver get(Configuration configuration) {
        InetAddressResolver javasOwn = configuration.builtinResolver();
        return new InetAddressResolver() {

            @Override
            public Stream<InetAddress> lookupByName(String host, LookupPolicy lookupPolicy)
                    throws UnknownHostException {
                NAMES_LOOKED_UP.add(host);
                if (host.endsWith(".invalid")) {
                    // RFC 6761: such names never exist, so they are answered without asking the network
                    throw new UnknownHostException(host);
                }
                return javasOwn.lookupByName(host, lookupPolicy);
            }

            @Override
            public String lookupByAddress(byte[] address) throws UnknownHostException {
                return javasOwn.lookupByAddress(address);
            }
        };
    }

    @Override
    public String name() {
        return "records host names for tests";
    }
}
