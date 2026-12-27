package io.github.todosievnikolay.signalferry.endpoint;

import io.github.todosievnikolay.signalferry.encryption.Encryption;
import io.github.todosievnikolay.signalferry.signature.WebhookSignature;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The headers that somebody has chosen for an endpoint, for example with the key of its server. The names are open. The
 * values are secrets: the database has them encrypted, and nobody gets to see them again.
 */
@Component
public class EndpointHeaders {

    /** Together with the longest values, this is more than most servers accept. */
    public static final int MAX = 10;
    public static final int MAX_VALUE_LENGTH = 2000;

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}");
    /** No line breaks, because a new header would begin after them. */
    private static final Pattern VALUE = Pattern.compile("[!-~]([ -~]{0," + (MAX_VALUE_LENGTH - 2) + "}[!-~])?");
    /** They belong to the connection, to the body or to the signature. */
    private static final Set<String> OURS = Set.of("host", "connection", "keep-alive", "upgrade", "te", "trailer", "expect",
            "transfer-encoding", "content-length", "content-type", "user-agent", WebhookSignature.ID_HEADER,
            WebhookSignature.TIMESTAMP_HEADER, WebhookSignature.SIGNATURE_HEADER);
    private static final TypeReference<Map<String, String>> MAP = new TypeReference<>() {
    };

    private final Encryption encryption;
    private final JsonMapper json;

    EndpointHeaders(Encryption encryption, JsonMapper json) {
        this.encryption = encryption;
        this.json = json;
    }

    /**
     * @param changes null as the value removes a header
     * @return without a difference between capital and small letters, as in HTTP
     */
    static SortedMap<String, String> merge(Map<String, String> before, Map<String, @Nullable String> changes) {
        SortedMap<String, String> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        result.putAll(before);
        Set<String> seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        changes.forEach((name, value) -> {
            if (!seen.add(name)) {
                throw new InvalidRequestException("the header " + name + " is there twice");
            }
            // otherwise the map would keep the old spelling of the name
            result.remove(name);
            if (value != null) {
                check(name, value);
                result.put(name, value);
            }
        });
        if (result.size() > MAX) {
            throw new InvalidRequestException("an endpoint can have " + MAX + " headers of its own at most");
        }
        return result;
    }

    private static void check(String name, String value) {
        if (!NAME.matcher(name).matches()) {
            throw new InvalidRequestException("the name of a header consists of letters, digits, hyphens, dots and underscores, "
                    + "100 at most");
        }
        String lowerCase = name.toLowerCase(Locale.ROOT);
        if (OURS.contains(lowerCase) || lowerCase.startsWith("signalferry-") || lowerCase.startsWith("proxy-")) {
            throw new InvalidRequestException("SignalFerry sets the header " + name + " itself");
        }
        if (!VALUE.matcher(value).matches()) {
            throw new InvalidRequestException("the value of " + name + " needs 1 to " + MAX_VALUE_LENGTH
                    + " characters of ASCII, without line breaks and without spaces at the ends");
        }
    }

    /** @return null if there are none */
    byte @Nullable [] encrypt(Map<String, String> headers, UUID endpointId) {
        return headers.isEmpty() ? null : encryption.encrypt(json.writeValueAsBytes(headers), endpointId);
    }

    /** @param encrypted null if there are none */
    public Map<String, String> decrypt(byte @Nullable [] encrypted, UUID endpointId) {
        return encrypted == null ? Map.of() : json.readValue(encryption.decrypt(encrypted, endpointId), MAP);
    }
}
