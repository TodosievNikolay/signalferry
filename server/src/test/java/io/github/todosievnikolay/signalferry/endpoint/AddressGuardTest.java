package io.github.todosievnikolay.signalferry.endpoint;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AddressGuardTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "127.0.0.1", "127.8.8.8", "0.0.0.0", "10.0.0.1", "10.255.255.255", "172.16.0.1", "172.31.255.255",
            "192.168.1.1", "169.254.169.254", "100.64.0.1", "100.127.255.255", "198.18.0.1", "198.19.255.255",
            "192.0.2.1", "203.0.113.9", "224.0.0.1", "255.255.255.255",
            "::1", "::", "fe80::1", "fc00::1", "fd12:3456::1", "ff02::1", "2001:db8::1", "3fff::1",
            // an IPv4 address inside an IPv6 one: mapped, NAT64 and 6to4 forms of 127.0.0.1 and 169.254.169.254
            "::ffff:127.0.0.1", "::ffff:169.254.169.254", "64:ff9b::7f00:1", "2002:7f00:1::", "2001:0:1::1"})
    void blocksEverythingThatIsNotPublic(String address) {
        assertThat(new AddressGuard(false).isAllowed(InetAddress.ofLiteral(address))).isFalse();
        assertThat(new AddressGuard(true).isAllowed(InetAddress.ofLiteral(address))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "1.1.1.1", "8.8.8.8", "9.255.255.255", "11.0.0.0", "100.63.255.255", "100.128.0.0", "172.15.255.255",
            "172.32.0.0", "192.167.255.255", "192.169.0.0", "198.17.255.255", "198.20.0.0", "223.255.255.255",
            "2606:4700:4700::1111", "2a00:1450:4001::1", "2001:4860:4860::8888"})
    void allowsPublicAddressesUpToTheEdgesOfTheBlockedRanges(String address) {
        assertThat(new AddressGuard(false).isAllowed(InetAddress.ofLiteral(address))).isTrue();
    }
}
