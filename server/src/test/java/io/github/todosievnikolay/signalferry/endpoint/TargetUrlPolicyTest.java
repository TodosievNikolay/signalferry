package io.github.todosievnikolay.signalferry.endpoint;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.todosievnikolay.signalferry.support.TestProperties;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class TargetUrlPolicyTest {

    private final TargetUrlPolicy strict = policy(false, false);
    private final TargetUrlPolicy development = policy(true, true);

    @ParameterizedTest
    @ValueSource(strings = {"https://example.com", "https://example.com:8443/hook?x=1", "HTTPS://EXAMPLE.com/a",
            "https://1.1.1.1/hook", "https://[2606:4700:4700::1111]/hook"})
    void acceptsPublicHttpsUrls(String url) {
        assertThatCode(() -> strict.check(url)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource(textBlock = """
            http://example.com,               must use https
            ftp://example.com,                must use https
            example.com/hook,                 must use https
            https:///hook,                    no valid host
            https://user:pw@example.com,      user name
            https://example.com/#part,        fragment
            https://example.com:0/,           port
            https://example.com:99999/,       port
            https://exa mple.com,             not valid
            https://localhost/hook,           public address
            https://api.LOCALHOST/hook,       public address
            https://127.0.0.1/hook,           public address
            https://169.254.169.254/latest,   public address
            https://[::1]/hook,               public address
            https://[::ffff:10.0.0.1]/hook,   public address""")
    void rejectsEverythingElseWithAReason(String url, String reason) {
        assertThatThrownBy(() -> strict.check(url)).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining(reason);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8080/hook", "http://127.0.0.1:9000", "https://192.168.1.5/hook"})
    void developmentSwitchesAllowLocalTargets(String url) {
        assertThatCode(() -> development.check(url)).doesNotThrowAnyException();
    }

    private static TargetUrlPolicy policy(boolean allowHttp, boolean allowPrivateNetworks) {
        return new TargetUrlPolicy(TestProperties.create(allowHttp, allowPrivateNetworks, TestProperties.MASTER_KEY),
                new AddressGuard(allowPrivateNetworks));
    }
}
