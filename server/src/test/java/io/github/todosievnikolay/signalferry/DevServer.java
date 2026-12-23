package io.github.todosievnikolay.signalferry;

import com.sun.net.httpserver.HttpServer;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.portal.PortalAccess;
import io.github.todosievnikolay.signalferry.support.MailServer;
import io.github.todosievnikolay.signalferry.support.TestDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.web.util.HtmlUtils;

/**
 * Starts everything for development with one command and without Docker: a throwaway PostgreSQL, the server on port
 * 8086, a mail server that shows every email instead of passing it on, and a demo receiver on port 8087 that prints every
 * webhook. A demo account has a week of invented history to look at. All data is gone after a restart.
 */
public final class DevServer {

    private static final int RECEIVER_PORT = 8087;
    /** See application-dev.yml. */
    private static final int MAIL_PORT = 3025;

    private DevServer() {
    }

    public static void main(String[] args) throws IOException {
        startDemoReceiver(new MailServer(MAIL_PORT));
        SpringApplication application = new SpringApplication(SignalFerryApplication.class);
        application.setAdditionalProfiles("hosted", "dev");
        application.addInitializers(new TestDatabase());
        ConfigurableApplicationContext context = application.run(args);
        Member member = DemoData.create(context, RECEIVER_PORT);
        String portal = context.getBean(PortalAccess.class)
                .createLink(member.tenantId(), "shop-23", null, Duration.ofDays(7)).url();
        System.out.println("""

                Dashboard               http://localhost:8086 with %s and %s
                Portal of a customer    %s
                API and documentation   http://localhost:8086/docs
                Admin token             dev-admin-token-not-a-secret
                Emails                  http://localhost:%d/mail
                Demo receiver           http://localhost:%d/ok (always 200), /fail (always 500), /flaky (every second)
                """.formatted(DemoData.EMAIL, DemoData.PASSWORD, portal, RECEIVER_PORT, RECEIVER_PORT));
    }

    private static String mailPage(MailServer mails) {
        StringBuilder page = new StringBuilder("<!DOCTYPE html><meta charset=utf-8><title>Emails</title><style>body{font:16px/1.5 "
                + "system-ui;max-width:760px;margin:24px auto;padding:0 16px}pre{white-space:pre-wrap;font:inherit}</style><h1>Emails</h1>");
        for (MailServer.Mail mail : mails.mails().reversed()) {
            page.append("<hr><h2>").append(HtmlUtils.htmlEscape(mail.subject())).append("</h2><p>To ")
                    .append(HtmlUtils.htmlEscape(mail.recipient())).append("</p><pre>")
                    .append(HtmlUtils.htmlEscape(mail.text()).replaceAll("http://localhost:8086/\\S+", "<a href=\"$0\">$0</a>"))
                    .append("</pre>");
        }
        return page.toString();
    }

    private static void startDemoReceiver(MailServer mails) throws IOException {
        HttpServer receiver = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), RECEIVER_PORT), 0);
        int[] calls = {0};
        receiver.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                boolean fail = path.equals("/fail") || (path.equals("/flaky") && ++calls[0] % 2 == 1);
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                System.out.printf("RECEIVER %s attempt %s -> %d  %s%n", path,
                        exchange.getRequestHeaders().getFirst("signalferry-attempt"), fail ? 500 : 200, body);
                byte[] answer = (fail ? "{\"error\":\"the order database is down\"}" : "{\"received\":true}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(fail ? 500 : 200, answer.length);
                exchange.getResponseBody().write(answer);
            }
        });
        receiver.createContext("/mail", exchange -> {
            try (exchange) {
                byte[] page = mailPage(mails).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                exchange.sendResponseHeaders(200, page.length);
                exchange.getResponseBody().write(page);
            }
        });
        receiver.start();
    }
}
