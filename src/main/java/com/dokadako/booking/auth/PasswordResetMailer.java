package com.dokadako.booking.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Sends the reset email once the transaction that created the link has committed, so no email goes out for a link
 * that was rolled back. It runs on the background thread of {@link PasswordResetService#request}, so a slow mail
 * server never slows down the API (and SMTP timeouts in application.yml keep it from hanging forever).
 */
@Component
class PasswordResetMailer {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetMailer.class);

    private final JavaMailSender mailSender;
    private final PasswordResetProperties properties;

    PasswordResetMailer(JavaMailSender mailSender, PasswordResetProperties properties) {
        this.mailSender = mailSender;
        this.properties = properties;
    }

    @TransactionalEventListener
    void send(PasswordResetRequested event) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(properties.mailFrom());
        message.setTo(event.email());
        message.setSubject("Reset your Booking Service password");
        message.setText("""
                Someone, hopefully you, asked to reset the password of your Booking Service account.

                Open this link within %d minutes to choose a new password:
                %s?token=%s

                If you did not ask for this, ignore this email: your password stays the same.
                """.formatted(properties.ttl().toMinutes(), properties.url(), event.token()));
        try {
            mailSender.send(message);
        } catch (MailException ex) {
            log.error("Could not send the password reset email to user {}: {}", event.userId(), causeChain(ex));
        }
    }

    /**
     * Only the exception classes, e.g. "MailSendException <- SMTPAddressFailedException": their messages can quote
     * the mail server's reply, which often names the recipient's address, and the failed message holds the token.
     */
    private static String causeChain(Throwable ex) {
        StringBuilder chain = new StringBuilder(ex.getClass().getSimpleName());
        for (Throwable cause = ex.getCause(); cause != null; cause = cause.getCause()) {
            chain.append(" <- ").append(cause.getClass().getSimpleName());
        }
        return chain.toString();
    }
}
