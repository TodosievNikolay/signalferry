package io.github.todosievnikolay.signalferry.endpoint;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Decides which IP addresses may receive webhooks.
 *
 * <p>Users choose the target URL, but the request is made from inside our network. Without this check a user could
 * point an endpoint at an internal service or at the cloud metadata address 169.254.169.254 and read the answer in the
 * delivery log (server-side request forgery).
 */
@Component
public class AddressGuard {

    private static final List<Range> BLOCKED_V4 = List.of(
            new Range("0.0.0.0", 8),        // "this" network; 0.0.0.0 reaches localhost on Linux
            new Range("10.0.0.0", 8),       // private
            new Range("100.64.0.0", 10),    // carrier-grade NAT, also used by cloud providers internally
            new Range("127.0.0.0", 8),      // loopback
            new Range("169.254.0.0", 16),   // link-local, cloud metadata
            new Range("172.16.0.0", 12),    // private
            new Range("192.0.0.0", 24),     // protocol assignments
            new Range("192.0.2.0", 24),     // documentation
            new Range("192.88.99.0", 24),   // old 6to4 relays
            new Range("192.168.0.0", 16),   // private
            new Range("198.18.0.0", 15),    // benchmarks
            new Range("198.51.100.0", 24),  // documentation
            new Range("203.0.113.0", 24),   // documentation
            new Range("224.0.0.0", 4),      // multicast
            new Range("240.0.0.0", 4));     // reserved and broadcast

    /** Only 2000::/3 is public address space in IPv6, so everything else is blocked without listing it. */
    private static final Range PUBLIC_V6 = new Range("2000::", 3);
    private static final List<Range> BLOCKED_V6 = List.of(
            new Range("2001::", 23),        // protocol assignments, includes Teredo tunnels
            new Range("2001:db8::", 32),    // documentation
            new Range("2002::", 16),        // 6to4: carries an IPv4 address inside
            new Range("3fff::", 20));       // documentation

    private final boolean allowPrivateNetworks;

    @Autowired
    AddressGuard(SignalFerryProperties properties) {
        this(properties.targets().allowPrivateNetworks());
    }

    public AddressGuard(boolean allowPrivateNetworks) {
        this.allowPrivateNetworks = allowPrivateNetworks;
    }

    public boolean isAllowed(InetAddress address) {
        if (allowPrivateNetworks) {
            return true;
        }
        // Java turns IPv4-mapped IPv6 addresses (::ffff:10.0.0.1) into Inet4Address, so they are covered as well
        return switch (address) {
            case Inet4Address v4 -> BLOCKED_V4.stream().noneMatch(range -> range.contains(v4));
            case Inet6Address v6 -> PUBLIC_V6.contains(v6) && BLOCKED_V6.stream().noneMatch(range -> range.contains(v6));
            default -> false;
        };
    }

    private record Range(byte[] network, int prefixLength) {

        Range(String network, int prefixLength) {
            this(InetAddress.ofLiteral(network).getAddress(), prefixLength);
        }

        boolean contains(InetAddress address) {
            byte[] bytes = address.getAddress();
            if (bytes.length != network.length) {
                return false;
            }
            int fullBytes = prefixLength / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (bytes[i] != network[i]) {
                    return false;
                }
            }
            int restBits = prefixLength % 8;
            int mask = 0xFF << (8 - restBits) & 0xFF;
            return restBits == 0 || (bytes[fullBytes] & mask) == (network[fullBytes] & mask);
        }
    }
}
