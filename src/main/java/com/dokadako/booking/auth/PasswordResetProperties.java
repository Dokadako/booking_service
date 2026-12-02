package com.dokadako.booking.auth;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param url      the page that receives {@code ?token=...} from the email and calls
 *                 {@code POST /api/auth/password-reset/confirm}
 * @param ttl      how long a link stays valid
 * @param mailFrom sender address of the email
 */
@ConfigurationProperties(prefix = "app.password-reset")
public record PasswordResetProperties(String url, Duration ttl, String mailFrom) {
}
