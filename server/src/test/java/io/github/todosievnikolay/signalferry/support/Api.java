package io.github.todosievnikolay.signalferry.support;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A small client that talks to the server like a real user: over HTTP with JSON. */
public final class Api {

    public static final String ADMIN_TOKEN = "test-admin-token-0123456789";

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final int port;
    private final String token;

    public Api(int port, String token) {
        this.port = port;
        this.token = token;
    }

    /** Creates a new tenant, so tests that share a server do not see each other's data. */
    public static Api newTenant(int port) {
        Response response = new Api(port, ADMIN_TOKEN).post("/admin/tenants", "{\"name\":\"Acme\"}");
        return new Api(port, response.json().get("apiKey").asString());
    }

    public record Response(int status, String text, HttpResponse<String> raw) {

        public JsonNode json() {
            return JSON.readTree(text);
        }
    }

    public Response get(String path) {
        return send("GET", path, null, Map.of());
    }

    public Response post(String path, String body) {
        return send("POST", path, body, Map.of());
    }

    public Response post(String path, String body, Map<String, String> headers) {
        return send("POST", path, body, headers);
    }

    public Response put(String path, String body) {
        return send("PUT", path, body, Map.of());
    }

    public Response patch(String path, String body) {
        return send("PATCH", path, body, Map.of());
    }

    public Response delete(String path) {
        return send("DELETE", path, null, Map.of());
    }

    public Response send(String method, String path, String body, Map<String, String> headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        headers.forEach(request::header);
        try {
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (!path.equals(ApiContract.PATH)) {
                ApiContract.check(port, method, path, response.statusCode());
            }
            return new Response(response.statusCode(), response.body(), response);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public void createConsumer(String key) {
        expect(200, put("/v1/consumers/" + key, "{\"name\":\"" + key + "\"}"));
    }

    public record CreatedEndpoint(UUID id, String secret) {
    }

    public CreatedEndpoint createEndpoint(String consumer, String url, String... eventTypes) {
        String body = JSON.writeValueAsString(Map.of("url", url, "eventTypes", eventTypes));
        JsonNode json = expect(201, post("/v1/consumers/" + consumer + "/endpoints", body)).json();
        return new CreatedEndpoint(UUID.fromString(json.at("/endpoint/id").asString()), json.get("secret").asString());
    }

    public UUID send(String consumer, String eventType, String payload) {
        Response response = expect(202, post("/v1/consumers/" + consumer + "/messages",
                "{\"eventType\":\"" + eventType + "\",\"payload\":" + payload + "}"));
        return UUID.fromString(response.json().get("id").asString());
    }

    /** The only delivery of a message. */
    public JsonNode deliveryOf(UUID messageId) {
        JsonNode data = expect(200, get("/v1/deliveries?messageId=" + messageId)).json().get("data");
        if (data.size() != 1) {
            throw new AssertionError("expected one delivery but got " + data);
        }
        return data.get(0);
    }

    public static Response expect(int status, Response response) {
        if (response.status() != status) {
            throw new AssertionError("expected " + status + " but got " + response.status() + ": " + response.text());
        }
        return response;
    }
}
