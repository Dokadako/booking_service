package com.dokadako.booking.user;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * ADMIN_EMAIL and ADMIN_PASSWORD. Checked when the application starts, so a mistake stops it with a clear
 * "failed to bind" message instead of starting without an admin.
 */
@ConfigurationProperties(prefix = "app.admin")
public record AdminProperties(String email, String password) {

    /** Higher than the 8 characters users need: the admin account can change every room. */
    static final int MIN_PASSWORD_LENGTH = 12;

    public AdminProperties {
        if (StringUtils.hasText(email) != StringUtils.hasText(password)) {
            throw new IllegalArgumentException(StringUtils.hasText(email)
                    ? "ADMIN_EMAIL is set but ADMIN_PASSWORD is not"
                    : "ADMIN_PASSWORD is set but ADMIN_EMAIL is not");
        }
        if (StringUtils.hasText(password) && password.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalArgumentException(
                    "ADMIN_PASSWORD must be at least %d characters".formatted(MIN_PASSWORD_LENGTH));
        }
        if (StringUtils.hasText(password) && !Passwords.fitsBCrypt(password)) {
            throw new IllegalArgumentException(
                    "ADMIN_PASSWORD must be at most %d bytes".formatted(Passwords.MAX_BYTES));
        }
    }

    boolean isSet() {
        return StringUtils.hasText(email);
    }
}
