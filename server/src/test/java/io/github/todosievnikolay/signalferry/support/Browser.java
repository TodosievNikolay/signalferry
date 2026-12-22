package io.github.todosievnikolay.signalferry.support;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** A small browser without JavaScript: it keeps cookies and fills in the hidden token of forms. */
public final class Browser {

    public static final String PASSWORD = "correct horse battery";

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Pattern TOKEN = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"");

    private final int port;
    private final Map<String, String> cookies = new LinkedHashMap<>();

    public Browser(int port) {
        this.port = port;
    }

    /** @param location where a redirect leads to, without the host */
    public record Page(int status, String text, String location, HttpResponse<String> raw) {

        /** The first part of the page that matches, or its first group if the pattern has one. */
        public String find(String regex) {
            Matcher matcher = Pattern.compile(regex).matcher(text);
            if (!matcher.find()) {
                throw new AssertionError("no " + regex + " in " + text);
            }
            return matcher.group(matcher.groupCount() == 0 ? 0 : 1);
        }

        public boolean asksToSignIn() {
            return status == 302 && location.startsWith("/login");
        }
    }

    public Map<String, String> cookies() {
        return cookies;
    }

    public Page get(String path) {
        return send(HttpRequest.newBuilder(uri(path)).GET());
    }

    /** Opens a page and sends one of its forms, like a person does. */
    public Page submit(String page, String action, String... namesAndValues) {
        Page opened = get(page);
        if (opened.status() != 200) {
            throw new AssertionError(page + " answered " + opened.status() + " " + opened.location());
        }
        Map<String, String> fields = fields(namesAndValues);
        fields.put("_csrf", opened.find(TOKEN.pattern()));
        return post(action, fields);
    }

    /** Without the token of the form, like a page of somebody else would do it. */
    public Page forge(String action, String... namesAndValues) {
        return post(action, fields(namesAndValues));
    }

    public Browser signIn(String email, String password) {
        Page answer = submit("/login", "/login", "email", email, "password", password);
        if (answer.status() != 302 || answer.asksToSignIn()) {
            throw new AssertionError("could not sign in: " + answer.status() + " " + answer.location());
        }
        return this;
    }

    private Page post(String path, Map<String, String> fields) {
        String body = fields.entrySet().stream().map(field -> encode(field.getKey()) + "=" + encode(field.getValue()))
                .collect(Collectors.joining("&"));
        return send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    private Page send(HttpRequest.Builder request) {
        request.header("Accept", "text/html");
        if (!cookies.isEmpty()) {
            request.header("Cookie", cookies.entrySet().stream().map(cookie -> cookie.getKey() + "=" + cookie.getValue())
                    .collect(Collectors.joining("; ")));
        }
        try {
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            response.headers().allValues("Set-Cookie").forEach(this::keep);
            String location = response.headers().firstValue("Location").map(URI::create)
                    .map(uri -> uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery())).orElse("");
            return new Page(response.statusCode(), response.body(), location, response);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private void keep(String setCookie) {
        List<String> parts = List.of(setCookie.split(";\\s*"));
        String[] pair = parts.getFirst().split("=", 2);
        if (parts.contains("Max-Age=0")) {
            cookies.remove(pair[0]);
        } else {
            cookies.put(pair[0], pair[1]);
        }
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private static Map<String, String> fields(String... namesAndValues) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            fields.put(namesAndValues[i], namesAndValues[i + 1]);
        }
        return fields;
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }
}
