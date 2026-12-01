package com.dokadako.booking.auth;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param secret base64-encoded HMAC key, at least 256 bits
 * @param ttl    how long an issued token stays valid
 */
@ConfigurationProperties(prefix = "app.jwt")
public record JwtProperties(String secret, Duration ttl) {

    /** Written into every token by TokenService and required by the decoder in SecurityConfig. */
    public static final String ISSUER = "booking-service";

    /** Tokens cannot be revoked, so a stolen one must not stay valid for long. */
    static final Duration MAX_TTL = Duration.ofHours(24);

    public JwtProperties {
        if (ttl == null || !ttl.isPositive() || ttl.compareTo(MAX_TTL) > 0) {
            throw new IllegalArgumentException("JWT_TTL must be positive and at most %d hours"
                    .formatted(MAX_TTL.toHours()));
        }
    }
}
