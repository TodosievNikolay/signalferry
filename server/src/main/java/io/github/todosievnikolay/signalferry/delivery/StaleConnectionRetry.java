package io.github.todosievnikolay.signalferry.delivery;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketException;
import org.apache.hc.client5.http.HttpRequestRetryStrategy;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.EndpointDetails;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.NoHttpResponseException;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.util.TimeValue;

/**
 * Repeats a request at once if it was sent over a kept-alive connection that the receiver was closing at that moment.
 * The receiver is healthy in this case, so the webhook should not wait for the retry schedule and the failure should
 * not count against the endpoint.
 *
 * <p>There is no limit on repetitions. After a restart of a receiver every pooled connection to it is dead; each
 * repetition removes one of them until a new connection is made. The total timeout of the attempt still applies.
 *
 * <p>All other failures belong to the queue. A new connection that breaks is a real failure and is not repeated here.
 */
class StaleConnectionRetry implements HttpRequestRetryStrategy {

    @Override
    public boolean retryRequest(HttpRequest request, IOException exception, int executions, HttpContext context) {
        boolean connectionBroke = exception instanceof NoHttpResponseException
                || (exception instanceof SocketException && !(exception instanceof ConnectException));
        return connectionBroke && wasReused(context);
    }

    private static boolean wasReused(HttpContext context) {
        EndpointDetails connection = HttpClientContext.cast(context).getEndpointDetails();
        return connection != null && connection.getRequestCount() > 1;
    }

    @Override
    public boolean retryRequest(HttpResponse response, int executions, HttpContext context) {
        return false;
    }

    @Override
    public TimeValue getRetryInterval(HttpResponse response, int executions, HttpContext context) {
        return TimeValue.ZERO_MILLISECONDS;
    }
}
