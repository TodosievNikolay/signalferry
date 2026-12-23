package io.github.todosievnikolay.signalferry.support;

import jakarta.mail.Address;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.awaitility.Awaitility;

/** A mail server that keeps every email for the test. It speaks just enough SMTP for SignalFerry, and no TLS. */
public final class MailServer implements AutoCloseable {

    private static final Pattern LINK = Pattern.compile("http://localhost:8086(/\\S+/\\S+)");

    private final ServerSocket socket;
    private final List<Mail> mails = new CopyOnWriteArrayList<>();
    private final List<String> commands = new CopyOnWriteArrayList<>();
    private final Map<String, String> refusals = new ConcurrentHashMap<>();

    public record Mail(String recipient, String subject, String text, MimeMessage raw) {

        /** The first link that leads somewhere, without the host. */
        public String link() {
            Matcher matcher = LINK.matcher(text);
            if (!matcher.find()) {
                throw new AssertionError("no link in " + text);
            }
            return matcher.group(1);
        }

        public String header(String name) {
            try {
                return raw.getHeader(name, null);
            } catch (MessagingException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** @param port 0 for any free one */
    public MailServer(int port) {
        try {
            socket = new ServerSocket(port, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Thread.ofPlatform().daemon().name("mail-server").start(this::accept);
    }

    public int port() {
        return socket.getLocalPort();
    }

    public List<Mail> mails() {
        return mails;
    }

    public List<Mail> mailsTo(String recipient) {
        return mails.stream().filter(mail -> mail.recipient().equals(recipient)).toList();
    }

    /** Every command of every client. */
    public List<String> commands() {
        return commands;
    }

    /** Waits until this address has got so many emails and returns the last one. */
    public Mail await(String recipient, int count) {
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> mailsTo(recipient).size() >= count);
        return mailsTo(recipient).get(count - 1);
    }

    /** Commands that begin like this get this answer from now on. */
    public void refuse(String command, String answer) {
        refusals.put(command, answer);
    }

    public void behave() {
        refusals.clear();
    }

    private void accept() {
        while (!socket.isClosed()) {
            try {
                Socket client = socket.accept();
                Thread.ofPlatform().daemon().start(() -> talk(client));
            } catch (IOException closed) {
                return;
            }
        }
    }

    private void talk(Socket client) {
        try (client; OutputStream out = client.getOutputStream();
                BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.ISO_8859_1))) {
            answer(out, "220 test");
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                String command = line;
                commands.add(command);
                String refusal = refusals.entrySet().stream().filter(entry -> command.startsWith(entry.getKey()))
                        .map(Map.Entry::getValue).findFirst().orElse(null);
                if (refusal != null) {
                    answer(out, refusal);
                } else if (command.equals("DATA")) {
                    answer(out, "354 go on");
                    keep(readData(in));
                    answer(out, "250 thank you");
                } else if (command.equals("QUIT")) {
                    answer(out, "221 bye");
                    return;
                } else {
                    answer(out, "250 ok");
                }
            }
        } catch (IOException e) {
            // the client is gone
        }
    }

    private static byte[] readData(BufferedReader in) throws IOException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        for (String line = in.readLine(); line != null && !line.equals("."); line = in.readLine()) {
            data.writeBytes((line.startsWith(".") ? line.substring(1) : line).getBytes(StandardCharsets.ISO_8859_1));
            data.writeBytes(new byte[] {'\r', '\n'});
        }
        return data.toByteArray();
    }

    private void keep(byte[] data) throws IOException {
        try {
            MimeMessage message = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(data));
            for (Address recipient : message.getAllRecipients()) {
                mails.add(new Mail(recipient.toString(), message.getSubject(),
                        message.getContent().toString().replace("\r\n", "\n"), message));
            }
        } catch (MessagingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void answer(OutputStream out, String line) throws IOException {
        out.write((line + "\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
