package io.github.todosievnikolay.signalferry.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/** All settings; see application.yml for the defaults and their reasons. */
@Validated
@ConfigurationProperties("signalferry")
public record SignalFerryProperties(
        @NotBlank @Size(min = 24, message = "must be at least 24 characters long") String adminToken,
        @NotBlank String masterKey,
        @NotNull DataSize maxRequestSize,
        @NotNull @Valid Targets targets,
        @NotNull @Valid Http http,
        @NotNull @Valid Dispatcher dispatcher,
        @NotNull @Valid Retry retry,
        @NotNull @Valid Circuit circuit,
        @NotNull @Valid Limits limits,
        @NotNull @Valid CleanUp cleanUp) {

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
     * What every tenant may use, unless the operator has set something else for it.
     */
    public record Limits(
            @Min(1) int messagesPerSecond,
            @Min(1) int endpoints,
            @NotNull DataSize payload,
            @Min(1) int retentionDays) {
    }

    /**
     * @param batchSize messages deleted in one transaction
     */
    public record CleanUp(@NotNull Duration every, @Min(1) int batchSize) {
    }

    /** Otherwise a second node could claim a delivery while the first one is still sending it. */
    @AssertTrue(message = "dispatcher.lease must be at least twice http.total-timeout")
    public boolean isLeaseLongerThanAnAttempt() {
        return dispatcher == null || http == null
                || dispatcher.lease().compareTo(http.totalTimeout().multipliedBy(2)) >= 0;
    }
}
