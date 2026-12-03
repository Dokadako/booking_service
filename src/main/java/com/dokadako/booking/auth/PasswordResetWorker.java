package com.dokadako.booking.auth;

import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import com.dokadako.booking.config.BackgroundWorkConfig;

/**
 * Processes reset requests in the background, on their own small thread pool (see BackgroundWorkConfig). The link
 * is created in its own transaction ({@link PasswordResetLinks}), which has ended before the email is sent, so a
 * slow mail server never holds a database connection. If something fails here, Spring logs the exception; the
 * caller has already answered.
 */
@Component
class PasswordResetWorker {

    private final PasswordResetLinks links;
    private final PasswordResetMailer mailer;

    PasswordResetWorker(PasswordResetLinks links, PasswordResetMailer mailer) {
        this.links = links;
        this.mailer = mailer;
    }

    @Async(BackgroundWorkConfig.PASSWORD_RESET_EXECUTOR)
    void process(String email, ClientIpKey ip) {
        links.createIfAllowed(email, ip).ifPresent(mailer::send);
    }
}
