package io.github.todosievnikolay.signalferry.tenant;

import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.activity.Actor;
import io.github.todosievnikolay.signalferry.activity.Entry;
import io.github.todosievnikolay.signalferry.web.Page;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Activity")
class ActivityController {

    private final ActivityLog log;

    ActivityController(ActivityLog log) {
        this.log = log;
    }

    /**
     * See who has changed what. Newest first: people of your team, API keys, customers in the portal, and SignalFerry
     * itself. Sending and reading are not in the log, and neither are links into the portal that an API key creates.
     *
     * @param consumer only what was about the consumer with this key
     * @param by only what somebody of this kind has done
     * @param subjectId only what was about this endpoint, key or member; this also works after it was deleted
     */
    @GetMapping("/v1/activity")
    @NeedsRight(KeyRight.ACTIVITY)
    Page<Entry> list(@AuthenticationPrincipal TenantPrincipal caller, @RequestParam(required = false) String consumer,
            @RequestParam(required = false) Actor.Kind by, @RequestParam(required = false) UUID subjectId,
            @RequestParam(required = false) UUID cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(Page.MAX_LIMIT) int limit) {
        return log.list(caller.tenantId(), new ActivityLog.Filter(consumer, by, subjectId), cursor, limit);
    }
}
