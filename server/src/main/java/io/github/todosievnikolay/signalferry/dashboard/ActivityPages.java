package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.activity.Actor;
import io.github.todosievnikolay.signalferry.activity.Entry;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.Page;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Who has changed what. Only for the team: a customer would see the names of people who work for the company. */
@HtmlController
class ActivityPages {

    private static final int LIMIT = 50;

    private final ActivityLog log;

    ActivityPages(ActivityLog log) {
        this.log = log;
    }

    /** @param subject the id of the endpoint, key or member that the list is about; there is no field for it */
    @GetMapping("/app/activity")
    String list(@AuthenticationPrincipal Member member, @RequestParam(defaultValue = "") String consumer,
            @RequestParam(required = false) Actor.@Nullable Kind by, @RequestParam(required = false) @Nullable UUID subject,
            @RequestParam(required = false) @Nullable UUID cursor, Model model) {
        String key = consumer.replace("\0", "").strip();
        Page<Entry> page = log.list(member.tenantId(), new ActivityLog.Filter(key.isEmpty() ? null : key, by, subject), cursor, LIMIT);
        model.addAttribute("page", page);
        model.addAttribute("consumer", key);
        model.addAttribute("by", by);
        model.addAttribute("kinds", Actor.Kind.values());
        model.addAttribute("subject", subject);
        model.addAttribute("firstPage", cursor == null);
        model.addAttribute("keptDays", log.keptDays());
        return "activity";
    }
}
