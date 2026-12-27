package io.github.todosievnikolay.signalferry.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * All settings; see application.yml for the defaults and their reasons.
 *
 * @param otherMasterKeys can still read what they have encrypted; needed while the master key is replaced
 * @param plans           what a hosted installation offers, the first one for everybody who has no other; usually empty
 * @param plansContact    the email address that people write to if they want another plan
 */
@Validated
@ConfigurationProperties("signalferry")
public record SignalFerryProperties(
        @NotBlank @Size(min = 24, message = "must be at least 24 characters long") String adminToken,
        @NotBlank String masterKey,
        @NotNull List<@NotBlank String> otherMasterKeys,
        @NotNull DataSize maxRequestSize,
        @NotNull @Valid Targets targets,
        @NotNull @Valid Http http,
        @NotNull @Valid Dispatcher dispatcher,
        @NotNull @Valid Retry retry,
        @NotNull @Valid Circuit circuit,
        @NotNull @Valid Limits limits,
        @NotNull List<@NotNull @Valid Plan> plans,
        @Nullable String plansContact,
        @NotNull @Valid CleanUp cleanUp,
        @NotNull @Valid Mail mail,
        @NotNull @Valid Warnings warnings,
        @NotNull @Valid Notices notices) {

    /**
     * Which URLs endpoints may use. Both switches exist for local development only.
     */
    public record Targets(boolean allowHttp, boolean allowPrivateNetworks) {
    }

    /**
     * @param totalTimeout hard limit for one attempt, however slowly the receiver sends its answer
     */
    public record Http(@NotNull Duration connectTimeout, @NotNull Duration totalTimeout) {
    }

    /**
     * @param maxInFlight            attempts one node makes at the same time
     * @param maxInFlightPerEndpoint keeps one slow receiver from taking all the slots
     * @param maxInFlightPerTenant   keeps one tenant with many slow receivers from taking all the slots
     * @param lease                  after this time a delivery claimed by a dead node becomes visible again
     */
    public record Dispatcher(
            boolean enabled,
            @Min(1) int maxInFlight,
            @Min(1) int maxInFlightPerEndpoint,
            @Min(1) int maxInFlightPerTenant,
            @Min(1) int batchSize,
            @NotNull Duration pollInterval,
            @NotNull Duration lease,
            @NotNull Duration shutdownGrace) {
    }

    /**
     * @param delays waiting times between attempts; the number of attempts is one more than the number of delays
     */
    public record Retry(
            @NotEmpty List<@NotNull Duration> delays,
            @DecimalMin("0.0") @DecimalMax("0.9") double jitter,
            @NotNull Duration maxRetryAfter) {
    }

    /**
     * @param failureThreshold consecutive failures after which the endpoint gets a break
     * @param disableAfter     an endpoint that only fails for this long is switched off
     */
    public record Circuit(
            @Min(1) int failureThreshold,
            @NotNull Duration openFor,
            @NotNull Duration maxOpenFor,
            @NotNull Duration disableAfter) {
    }

    /**
     * What every tenant may use, unless its plan says something else or the operator has set something for it.
     */
    public record Limits(
            @Min(1) int messagesPerSecond,
            @Min(1) int endpoints,
            @NotNull DataSize payload,
            @Min(1) int retentionDays) {
    }

    /**
     * @param id        the database contains it, so it must stay the same
     * @param price     as people read it; SignalFerry does not collect money
     * @param softLimit whether more messages than that are accepted as well
     */
    public record Plan(
            @NotBlank String id,
            @NotBlank String name,
            @NotBlank String price,
            @Min(1) long messagesPerMonth,
            boolean softLimit,
            @NotNull @Valid Limits limits) {
    }

    @AssertTrue(message = "every plan needs an id of its own")
    public boolean isEveryPlanUnique() {
        return plans == null || plans.stream().map(Plan::id).distinct().count() == plans.size();
    }

    @AssertTrue(message = "plans-contact is required when there are plans")
    public boolean isPlansContactKnown() {
        return plans == null || plans.isEmpty() || (plansContact != null && !plansContact.isBlank());
    }

    /**
     * @param batchSize    messages deleted in one transaction
     * @param activityDays how long the log remembers who has changed what
     */
    public record CleanUp(@NotNull Duration every, @Min(1) int batchSize, @Min(1) int activityDays) {
    }

    /**
     * The mail server that takes emails for people who use the dashboard. Without a host SignalFerry sends none.
     *
     * @param from the sender, with a name if you like: {@code SignalFerry <hooks@example.com>}
     */
    public record Mail(
            @Nullable String host,
            @Min(1) @Max(65535) int port,
            @Nullable String username,
            @Nullable String password,
            @NotNull Security security,
            @Nullable String from,
            @NotNull Duration pollInterval) {

        /** NONE is for a mail server on the same computer only: links to accounts would travel in the clear. */
        public enum Security { STARTTLS, TLS, NONE }

        public boolean enabled() {
            return host != null && !host.isBlank();
        }

        @AssertTrue(message = "from is required when there is a host")
        public boolean isSenderKnown() {
            return !enabled() || (from != null && !from.isBlank());
        }

        /** The generated one would contain the password. */
        @Override
        public String toString() {
            return "Mail[host=" + host + ", port=" + port + "]";
        }
    }

    /**
     * Emails about endpoints with problems.
     *
     * @param after how long an endpoint has to fail before it is worth an email
     * @param pause the shortest time between two emails to one tenant; meanwhile news are collected
     */
    public record Warnings(@NotNull Duration every, @NotNull Duration after, @NotNull Duration pause) {
    }

    /**
     * Notices about endpoints with problems. From when on an endpoint is worth one is the same as for the emails.
     *
     * @param every how often it looks for news
     * @param pause the shortest time between the notices to one tenant; meanwhile news is collected
     */
    public record Notices(@NotNull Duration every, @NotNull Duration pause) {
    }

    /** Otherwise a second node could claim a delivery while the first one is still sending it. */
    @AssertTrue(message = "dispatcher.lease must be at least twice http.total-timeout")
    public boolean isLeaseLongerThanAnAttempt() {
        return dispatcher == null || http == null
                || dispatcher.lease().compareTo(http.totalTimeout().multipliedBy(2)) >= 0;
    }
}
