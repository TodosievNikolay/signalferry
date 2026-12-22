package io.github.todosievnikolay.signalferry.delivery;

import io.github.todosievnikolay.signalferry.endpoint.AddressGuard;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.apache.hc.client5.http.DnsResolver;

/**
 * Checks addresses at the only place where it is safe: the connection goes to exactly the addresses returned here.
 *
 * <p>Checking the host first and letting the HTTP client resolve it again would leave a gap. A malicious DNS server
 * could answer with a public address for the check and with a private one for the connection (DNS rebinding).
 */
class GuardedDnsResolver implements DnsResolver {

    static class AddressBlockedException extends UnknownHostException {

        AddressBlockedException() {
            // the address is not named: it would tell the user something about our internal network
            super("the host does not resolve to a public address");
        }
    }

    private final DnsResolver delegate;
    private final AddressGuard guard;

    GuardedDnsResolver(DnsResolver delegate, AddressGuard guard) {
        this.delegate = delegate;
        this.guard = guard;
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        InetAddress[] addresses = delegate.resolve(host);
        for (InetAddress address : addresses) {
            if (!guard.isAllowed(address)) {
                throw new AddressBlockedException();
            }
        }
        return addresses;
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        return delegate.resolveCanonicalHostname(host);
    }
}
