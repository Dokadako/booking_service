package com.dokadako.booking.auth;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * Checked at startup, so a mistake stops the application instead of producing broken links in emails.
 *
 * @param url      the page that receives {@code ?token=...} from the email and calls
 *                 {@code POST /api/auth/password-reset/confirm}
 * @param ttl      how long a link stays valid
 * @param mailFrom sender address of the email
 */
@ConfigurationProperties(prefix = "app.password-reset")
public record PasswordResetProperties(String url, Duration ttl, String mailFrom) {

    public PasswordResetProperties {
        if (!StringUtils.hasText(url) || url.contains("?") || url.contains("#")) {
            throw new IllegalArgumentException("PASSWORD_RESET_URL must be set, without '?' or '#'");
        }
        // The link carries the token; over plain http anyone on the way could read it and take the account.
        if (!isHttpsOrLocalHttp(url)) {
            throw new IllegalArgumentException("PASSWORD_RESET_URL must use https (http only for localhost)");
        }
        if (ttl == null || !ttl.isPositive() || ttl.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException("app.password-reset.ttl must be positive and at most 1 hour");
        }
        if (!StringUtils.hasText(mailFrom)) {
            throw new IllegalArgumentException("MAIL_FROM must be set");
        }
    }

    /**
     * Parsed, not compared as text: "http://localhost.attacker.example" and "http://localhost@attacker.example"
     * both start with "http://localhost" but send the token to attacker.example.
     */
    private static boolean isHttpsOrLocalHttp(String url) {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException ex) {
            return false;
        }
        if (uri.getHost() == null || uri.getUserInfo() != null) {
            return false;
        }
        return "https".equals(uri.getScheme())
                || ("http".equals(uri.getScheme()) && "localhost".equals(uri.getHost()));
    }
}
