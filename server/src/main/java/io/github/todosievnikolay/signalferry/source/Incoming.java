package io.github.todosievnikolay.signalferry.source;

import java.util.Arrays;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * A request of a sender as it has arrived. Signatures cover these bytes, so nobody may read the JSON and write it again
 * before the check.
 *
 * @param headers         finds a header by its name, in upper or lower case
 * @param secretInAddress the last part of the address, for senders that cannot sign
 */
record Incoming(Function<String, @Nullable String> headers, @Nullable String secretInAddress, byte[] body) {

    /** The first of these headers that exists. */
    @Nullable String header(String... names) {
        return Arrays.stream(names).map(headers).filter(value -> value != null && !value.isEmpty()).findFirst().orElse(null);
    }

    String signature(String... names) {
        String value = header(names);
        if (value == null) {
            throw new BadSignatureException("the header " + names[0] + " with the signature is missing");
        }
        return value;
    }
}
