package com.dokadako.booking;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import com.jayway.jsonpath.JsonPath;

/**
 * Mailpit, the mail server compose.yaml runs for local development: it accepts every email over SMTP and keeps it.
 * Tests read the emails through its HTTP API (https://mailpit.axllent.org/docs/api-v1/).
 */
public class MailpitContainer extends GenericContainer<MailpitContainer> {

    private static final int SMTP_PORT = 1025;
    private static final int HTTP_PORT = 8025;

    /** Mailpit runs on this machine, so its API is called without the proxy that other HTTP traffic may need. */
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

    public MailpitContainer(String image) {
        super(DockerImageName.parse(image));
        withExposedPorts(SMTP_PORT, HTTP_PORT);
        waitingFor(Wait.forHttp("/readyz").forPort(HTTP_PORT));
    }

    /** The port on this machine where Mailpit accepts SMTP. */
    public int getSmtpPort() {
        return getMappedPort(SMTP_PORT);
    }

    /** An email as Mailpit received it. */
    public record Email(String from, String to, String subject, String text) {
    }

    /** Every email Mailpit has received for this email address so far, oldest first. */
    public List<Email> emailsTo(String emailAddress) {
        String query = URLEncoder.encode("to:\"" + emailAddress + "\"", StandardCharsets.UTF_8);
        List<String> newestFirst = JsonPath.read(get("/api/v1/search?query=" + query), "$.messages[*].ID");
        return newestFirst.reversed().stream()
                .map(id -> emailIn(get("/api/v1/message/" + id)))
                .toList();
    }

    private static Email emailIn(String messageJson) {
        return new Email(
                JsonPath.read(messageJson, "$.From.Address"),
                JsonPath.read(messageJson, "$.To[0].Address"),
                JsonPath.read(messageJson, "$.Subject"),
                JsonPath.read(messageJson, "$.Text"));
    }

    private String get(String path) {
        URI uri = URI.create("http://%s:%d%s".formatted(getHost(), getMappedPort(HTTP_PORT), path));
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Mailpit answered %d to GET %s: %s"
                        .formatted(response.statusCode(), path, response.body()));
            }
            return response.body();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while reading emails from Mailpit", ex);
        }
    }
}
