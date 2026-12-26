package io.github.todosievnikolay.signalferry.source;

import io.github.todosievnikolay.signalferry.message.MessageService;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.RequestTooLargeException;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** The door for other programs. They have no API key: the signature shows who they are. */
@Hidden
@RestController
class IncomingController {

    private final SourceReceiver receiver;

    IncomingController(SourceReceiver receiver) {
        this.receiver = receiver;
    }

    /** @param duplicate whether this event has arrived before, so that nothing new was sent */
    record Received(UUID id, boolean duplicate) {
    }

    @PostMapping({SourceService.PATH + "{id}", SourceService.PATH + "{id}/{secret}"})
    Received receive(@PathVariable String id, @PathVariable(required = false) @Nullable String secret, HttpServletRequest request)
            throws IOException {
        SourceReceiver.Target source = receiver.find(uuid(id));
        byte[] body;
        try {
            body = request.getInputStream().readAllBytes();
        } catch (RequestTooLargeException e) {
            throw receiver.refuse(source, HttpStatus.CONTENT_TOO_LARGE, e.getMessage());
        }
        MessageService.Accepted accepted = receiver.receive(source, new Incoming(request::getHeader, secret, body));
        return new Received(accepted.id(), accepted.replayed());
    }

    /** For an address that was copied incompletely "not found" says more than "not valid". */
    private static UUID uuid(String text) {
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException e) {
            throw new NotFoundException("source");
        }
    }

    @ExceptionHandler
    ProblemDetail refused(RefusedException e) {
        return ProblemDetail.forStatusAndDetail(e.status(), e.getMessage());
    }
}
