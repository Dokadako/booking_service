package com.dokadako.booking.auth;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/**
 * Sends the reset email. Called after the link's transaction has ended, on the background thread of
 * {@link PasswordResetService#requestReset}; the SMTP timeouts in application.yml keep it from hanging forever.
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

    void send(NewResetLink link) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(properties.mailFrom());
        message.setTo(link.email());
        message.setSubject("Reset your Booking Service password");
        message.setText("""
                Someone, hopefully you, asked to reset the password of your Booking Service account.

                Open this link within %d minutes to choose a new password:
                %s?token=%s

                If you did not ask for this, ignore this email: your password stays the same.
                """.formatted(properties.ttl().toMinutes(), properties.url(), link.token()));
        try {
            mailSender.send(message);
        } catch (MailException ex) {
            log.error("Could not send the password reset email to user {}: {}", link.userId(), describe(ex));
        }
    }

    /**
     * The exception classes, e.g. "MailSendException, SendFailedException, SMTPAddressFailedException" for a rejected
     * recipient — enough to tell it from a login or TLS failure. Never their messages: those quote the mail server's
     * reply, which often names the recipient's address, and the failed message, which holds the token.
     */
    static String describe(MailException ex) {
        List<Throwable> problems = new ArrayList<>();
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            problems.add(cause);
        }
        // A rejected recipient is reported per message, not as a cause.
        if (ex instanceof MailSendException sendFailure) {
            for (Exception messageFailure : sendFailure.getMessageExceptions()) {
                for (Throwable cause = messageFailure; cause != null; cause = cause.getCause()) {
                    problems.add(cause);
                }
            }
        }
        return String.join(", ", problems.stream().map(problem -> problem.getClass().getSimpleName()).toList());
    }
}
