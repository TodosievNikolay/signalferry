package io.github.todosievnikolay.signalferry.web;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.MissingRequestValueException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.ModelAndView;

/** The counterpart of ApiExceptionHandler for the dashboard; it has to be asked first. */
@ControllerAdvice(annotations = HtmlController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class HtmlExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(HtmlExceptionHandler.class);

    /** An id that is no UUID cannot belong to anything either. */
    @ExceptionHandler({NotFoundException.class, MethodArgumentTypeMismatchException.class})
    ModelAndView notFound(HttpServletRequest request) {
        return page(request, HttpStatus.NOT_FOUND, null);
    }

    @ExceptionHandler(SignedOutException.class)
    String signedOut() {
        return "redirect:/login?expired";
    }

    @ExceptionHandler(SecondFactorMissingException.class)
    String secondFactorMissing() {
        return "redirect:/app/account/second-factor";
    }

    @ExceptionHandler
    ModelAndView forbidden(ForbiddenException e, HttpServletRequest request) {
        return page(request, HttpStatus.FORBIDDEN, e.getMessage());
    }

    @ExceptionHandler
    ModelAndView conflict(ConflictException e, HttpServletRequest request) {
        return page(request, HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler({InvalidRequestException.class, MissingRequestValueException.class})
    ModelAndView invalid(Exception e, HttpServletRequest request) {
        return page(request, HttpStatus.BAD_REQUEST, e instanceof InvalidRequestException ? e.getMessage() : null);
    }

    @ExceptionHandler
    ModelAndView unexpected(Exception e, HttpServletRequest request) {
        log.error("Unexpected error in the dashboard", e);
        return page(request, HttpStatus.INTERNAL_SERVER_ERROR, null);
    }

    /** The template is also used by Spring Boot for errors outside the controllers, so the names follow its model. */
    private static ModelAndView page(HttpServletRequest request, HttpStatus status, String detail) {
        ModelAndView page = new ModelAndView("error", status);
        page.addObject("status", status.value());
        // the page looks different in the portal
        page.addObject("path", request.getRequestURI().substring(request.getContextPath().length()));
        page.addObject("detail", detail);
        return page;
    }
}
