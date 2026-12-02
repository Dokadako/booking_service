package com.dokadako.booking.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Sends the reset email after the request's transaction commits, on another thread. The response therefore takes
 * the same time whether or not an email is sent, so it does not reveal which addresses are registered, and a slow
 * mail server does not slow down the API.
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

    @Async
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
            // The token is not logged: anyone who can read the logs could use it.
            log.error("Could not send the password reset email to {}", event.email(), ex);
        }
    }
}
