package io.github.todosievnikolay.signalferry.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AccountRulesTest {

    @Test
    void passwordsHaveALengthThatBcryptCanUse() {
        assertThat(Passwords.problem(null)).isPresent();
        assertThat(Passwords.problem("a".repeat(11))).isPresent();
        assertThat(Passwords.problem("a".repeat(12))).isEmpty();
        assertThat(Passwords.problem("a".repeat(72))).isEmpty();
        assertThat(Passwords.problem("a".repeat(73))).isPresent();
        // 40 characters, but 80 bytes
        assertThat(Passwords.problem("ж".repeat(40))).isPresent();
    }

    @ParameterizedTest
    @CsvSource({"2001:db8:1:1::1, 2001:db8:1:1:ffff::9, true", "2001:db8:1:1::1, 2001:db8:1:2::1, false",
            "192.0.2.1, 192.0.2.1, true", "192.0.2.1, 192.0.2.2, false", "unknown, unknown, true"})
    void anIpv6NetworkCountsAsOneAddress(String first, String second, boolean same) {
        assertThat(Throttle.network(first).equals(Throttle.network(second))).isEqualTo(same);
    }

    @Test
    void linksUseThePublicAddress() {
        assertThat(new DashboardProperties(URI.create("https://hooks.example.com/"), false).link("/join/x"))
                .isEqualTo("https://hooks.example.com/join/x");
        assertThat(new DashboardProperties(URI.create("https://hooks.example.com"), false).https()).isTrue();
        assertThat(new DashboardProperties(URI.create("http://localhost:8086"), false).https()).isFalse();
    }
}
