package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.web.SignedOutException;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** What the header of every page needs. */
@ControllerAdvice(basePackageClasses = PageFrame.class)
class PageFrame {

    private final AccountService accounts;

    PageFrame(AccountService accounts) {
        this.accounts = accounts;
    }

    /**
     * It runs before every page and every action. Removing a member ends the sessions that exist at that moment, but
     * somebody who is just signing in gets a new one a moment later. It must not work either.
     */
    @ModelAttribute
    void header(@AuthenticationPrincipal @Nullable Member member, Model model, HttpServletRequest request)
            throws ServletException {
        String company = member == null ? null : accounts.companyOf(member).orElse(null);
        if (company == null) {
            request.logout();
            throw new SignedOutException();
        }
        model.addAttribute("member", member);
        model.addAttribute("company", company);
    }
}
