package io.github.todosievnikolay.signalferry.demo;

import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.signature.WebhookSignature;
import io.github.todosievnikolay.signalferry.signature.WebhookVerificationException;
import io.github.todosievnikolay.signalferry.signature.WebhookVerifier;
import io.swagger.v3.oas.annotations.Hidden;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Plays the server of a customer for the visitors of the start page. It checks signatures like a real one and tells in its
 * answer what it has checked. SignalFerry keeps the start of every answer, and that is where the start page has it from.
 */
@Hidden
@RestController
class DemoReceiver {

    static final String PATH = "/demo/receiver/";

    private final DemoService demo;

    DemoReceiver(DemoService demo) {
        this.demo = demo;
    }

    @PostMapping(PATH + "{consumerId}")
    ResponseEntity<Map<String, Object>> receive(@PathVariable UUID consumerId,
            @RequestHeader(name = WebhookSignature.ID_HEADER, required = false) @Nullable String id,
            @RequestHeader(name = WebhookSignature.TIMESTAMP_HEADER, required = false) @Nullable String timestamp,
            @RequestHeader(name = WebhookSignature.SIGNATURE_HEADER, required = false) @Nullable String signature,
            @RequestBody(required = false) byte @Nullable [] body) {
        DemoService.Receiver receiver = demo.receiver(consumerId);
        if (receiver.down()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", "closed for repairs"));
        }
        if (receiver.secrets().stream().noneMatch(secret -> isRight(secret, id, timestamp, signature, body))) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "wrong signature"));
        }
        Map<String, Object> checked = new LinkedHashMap<>();
        checked.put(WebhookSignature.ID_HEADER, id);
        checked.put(WebhookSignature.TIMESTAMP_HEADER, timestamp);
        checked.put(WebhookSignature.SIGNATURE_HEADER, signature);
        return ResponseEntity.ok(Map.of("checked", checked));
    }

    private static boolean isRight(SigningSecret secret, @Nullable String id, @Nullable String timestamp,
            @Nullable String signature, byte @Nullable [] body) {
        try {
            new WebhookVerifier(secret).verify(id, timestamp, signature, body == null ? new byte[0] : body);
            return true;
        } catch (WebhookVerificationException e) {
            return false;
        }
    }
}
