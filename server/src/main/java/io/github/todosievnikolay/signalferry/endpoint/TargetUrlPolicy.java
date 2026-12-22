package io.github.todosievnikolay.signalferry.endpoint;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Checks a URL when an endpoint is saved, to give the user an early and clear error.
 *
 * <p>This is not the security boundary: a host name may resolve to another address later. The address is checked again
 * for every connection, see {@code GuardedDnsResolver}.
 */
@Component
class TargetUrlPolicy {

    private static final int MAX_LENGTH = 2000;

    private final boolean allowHttp;
    private final boolean allowPrivateNetworks;
    private final AddressGuard guard;

    TargetUrlPolicy(SignalFerryProperties properties, AddressGuard guard) {
        this.allowHttp = properties.targets().allowHttp();
        this.allowPrivateNetworks = properties.targets().allowPrivateNetworks();
        this.guard = guard;
    }

    void check(String url) {
        if (url.length() > MAX_LENGTH) {
            throw new InvalidRequestException("the URL is longer than " + MAX_LENGTH + " characters");
        }
        URI uri = parse(url);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !(allowHttp && scheme.equals("http"))) {
            throw new InvalidRequestException(allowHttp ? "the URL must use https or http" : "the URL must use https");
        }
        // getHost() is null for names java.net.URI cannot parse, for example with an underscore
        if (uri.getHost() == null) {
            throw new InvalidRequestException("the URL has no valid host");
        }
        if (uri.getRawUserInfo() != null) {
            throw new InvalidRequestException("the URL must not contain a user name or password");
        }
        if (uri.getRawFragment() != null) {
            throw new InvalidRequestException("the URL must not contain a fragment");
        }
        if (uri.getPort() == 0 || uri.getPort() > 65535) {
            throw new InvalidRequestException("the URL has an invalid port");
        }
        checkHost(uri.getHost().toLowerCase(Locale.ROOT));
    }

    private void checkHost(String host) {
        boolean localName = host.equals("localhost") || host.endsWith(".localhost");
        boolean blockedAddress = literalAddress(host).filter(address -> !guard.isAllowed(address)).isPresent();
        if (blockedAddress || localName && !allowPrivateNetworks) {
            throw new InvalidRequestException("the URL must point to a public address");
        }
    }

    private static Optional<InetAddress> literalAddress(String host) {
        try {
            return Optional.of(InetAddress.ofLiteral(host));
        } catch (IllegalArgumentException isAName) {
            return Optional.empty();
        }
    }

    private static URI parse(String url) {
        try {
            return new URI(url);
        } catch (URISyntaxException e) {
            throw new InvalidRequestException("the URL is not valid");
        }
    }
}
