package io.github.todosievnikolay.signalferry.account;

import java.util.List;
import java.util.Optional;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.stereotype.Component;

/** Checks email and password. */
@Component
class SignInProvider implements AuthenticationProvider {

    private final AccountService accounts;
    private final Passwords passwords;
    private final Throttle throttle;

    SignInProvider(AccountService accounts, Passwords passwords, Throttle throttle) {
        this.accounts = accounts;
        this.passwords = passwords;
        this.throttle = throttle;
    }

    @Override
    public Authentication authenticate(Authentication request) {
        String email = Emails.normalise(request.getName());
        String address = request.getDetails() instanceof WebAuthenticationDetails details
                ? details.getRemoteAddress() : "unknown";
        if (!throttle.allowSignIn(email, address)) {
            throw new LockedException("too many tries");
        }
        Optional<AccountService.Credentials> found = accounts.credentials(email);
        String hash = found.map(AccountService.Credentials::passwordHash).orElse(null);
        if (!passwords.matches(String.valueOf(request.getCredentials()), hash)) {
            throw new BadCredentialsException("wrong email or password");
        }
        throttle.signedIn(email, address);
        UsernamePasswordAuthenticationToken result =
                UsernamePasswordAuthenticationToken.authenticated(found.orElseThrow().member(), null, List.of());
        result.setDetails(request.getDetails());
        return result;
    }

    @Override
    public boolean supports(Class<?> type) {
        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(type);
    }
}
