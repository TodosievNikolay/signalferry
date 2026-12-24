package io.github.todosievnikolay.signalferry.demo;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param enabled whether visitors see a start page on which everybody can send a webhook to a receiver in this server.
 *                Otherwise the start page is the dashboard
 */
@ConfigurationProperties("signalferry.demo")
public record DemoProperties(boolean enabled) {
}
