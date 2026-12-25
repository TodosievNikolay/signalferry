package io.github.todosievnikolay.signalferry.web;

import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springdoc.core.providers.SpringDocJavadocProvider;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.util.HtmlUtils;

/**
 * Makes the documentation of the API out of the Javadoc of the controllers, so there is one text and not two. The first
 * sentence becomes the heading of the call, the rest its explanation, and every {@code @throws} an answer with an error.
 */
@Component
public class ApiDocumentation extends SpringDocJavadocProvider implements OperationCustomizer {

    static final String PROBLEM = "Problem";

    /** What {@link ApiExceptionHandler} answers. */
    private static final Map<String, HttpStatus> STATUS = Map.of(
            "MonthlyLimitException", HttpStatus.PAYMENT_REQUIRED,
            "NotFoundException", HttpStatus.NOT_FOUND,
            "ConflictException", HttpStatus.CONFLICT,
            "ContentTooLargeException", HttpStatus.CONTENT_TOO_LARGE,
            "TooManyRequestsException", HttpStatus.TOO_MANY_REQUESTS);

    /** They mean the same everywhere. */
    private static final Map<String, String> PARAMETERS = Map.of(
            "consumer", "The key of the consumer: your own id of this customer",
            "cursor", "The `nextCursor` of the page before; leave it out to get the first page",
            "limit", "How many entries one page has at most");

    @Override
    public Operation customize(Operation operation, HandlerMethod handler) {
        String heading = operation.getSummary();
        String text = operation.getDescription();
        if (heading != null && text != null && text.startsWith(heading)) {
            operation.setDescription(text.substring(heading.length()).replaceFirst("^\\.?\\s*", ""));
        }
        for (Parameter parameter : operation.getParameters() == null ? List.<Parameter>of() : operation.getParameters()) {
            if (parameter.getDescription() == null) {
                parameter.setDescription(PARAMETERS.get(parameter.getName()));
            }
        }
        if (Arrays.stream(handler.getMethodParameters()).anyMatch(ApiDocumentation::canBeInvalid)) {
            addError(operation, HttpStatus.BAD_REQUEST, "Something in the request is not valid");
        }
        getMethodJavadocThrows(handler.getMethod()).forEach((exception, reason) ->
                addError(operation, status(exception), reason));
        return operation;
    }

    private static boolean canBeInvalid(MethodParameter parameter) {
        return parameter.hasParameterAnnotation(RequestBody.class) || parameter.hasParameterAnnotation(RequestParam.class)
                || parameter.hasParameterAnnotation(PathVariable.class) && parameter.getParameterType() == UUID.class;
    }

    private static HttpStatus status(String exception) {
        HttpStatus status = STATUS.get(exception.substring(exception.lastIndexOf('.') + 1));
        if (status == null) {
            throw new IllegalStateException("which status belongs to " + exception + "?");
        }
        return status;
    }

    /** @param reason a sentence without a full stop */
    public static void addError(Operation operation, HttpStatus status, String reason) {
        Map<String, Object> example = new LinkedHashMap<>();
        example.put("title", status.getReasonPhrase());
        example.put("status", status.value());
        example.put("detail", StringUtils.uncapitalize(reason));
        operation.getResponses().addApiResponse("" + status.value(), new ApiResponse().description(reason)
                .content(new Content().addMediaType(MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                        new io.swagger.v3.oas.models.media.MediaType().example(example)
                                .schema(new Schema<>().$ref("#/components/schemas/" + PROBLEM)))));
    }

    @Override
    public String getClassJavadoc(Class<?> type) {
        return markdown(super.getClassJavadoc(type));
    }

    @Override
    public Map<String, String> getRecordClassParamJavadoc(Class<?> type) {
        return sentences(super.getRecordClassParamJavadoc(type));
    }

    @Override
    public String getMethodJavadocDescription(Method method) {
        return markdown(super.getMethodJavadocDescription(method));
    }

    @Override
    public String getMethodJavadocReturn(Method method) {
        return sentence(super.getMethodJavadocReturn(method));
    }

    @Override
    public Map<String, String> getMethodJavadocThrows(Method method) {
        return sentences(super.getMethodJavadocThrows(method));
    }

    @Override
    public String getParamJavadoc(Method method, String name) {
        return sentence(super.getParamJavadoc(method, name));
    }

    @Override
    public String getFirstSentence(@Nullable String text) {
        return text == null ? "" : text.split("\\.(\\s|$)|\n\n", 2)[0];
    }

    private static Map<String, String> sentences(Map<String, String> texts) {
        return texts.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, it -> sentence(it.getValue())));
    }

    /** What follows a tag such as {@code @param} begins with a small letter. */
    private static String sentence(@Nullable String html) {
        return StringUtils.capitalize(markdown(html));
    }

    static String markdown(@Nullable String html) {
        return html == null ? "" : Arrays.stream(html.strip().split("\\s*<p>\\s*"))
                .map(paragraph -> HtmlUtils.htmlUnescape(paragraph.replaceAll("\\s+", " ").replaceAll("</?code>", "`")))
                .collect(Collectors.joining("\n\n"));
    }
}
