package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.util.Map;

import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import jakarta.mail.Address;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.InternetAddress;

/**
 * The email, and what is logged when it cannot be sent. That it reaches a real SMTP server is shown by the
 * password reset integration tests. The failures are built as JavaMailSenderImpl and Angus Mail build them, because
 * what they carry decides what a careless log line would reveal.
 */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class PasswordResetMailerTest {

    private static final long USER_ID = 42L;
    private static final String EMAIL = "user@test.local";

    /** 43 URL-safe characters, as PasswordResetLinks makes them. */
    private static final String TOKEN = "q3Ny-Vb9_xKp2LmZt8WcR4hJd6FsYa1E0uGiNoTbQe7";

    private static final NewResetLink LINK = new NewResetLink(USER_ID, EMAIL, TOKEN);

    private static final String RESET_PAGE = "https://booking.example/reset-password";
    private static final String SENDER = "no-reply@booking.example";

    @Mock
    private JavaMailSender mailSender;

    // --- the email ---

    @Test
    void shouldEmailTheLinkWithTheTokenToTheAccount() {
        // when
        mailerWithLinksValidFor(Duration.ofMinutes(10)).send(LINK);

        // then
        SimpleMailMessage email = sentEmail();
        assertThat(email.getTo()).as("to").containsExactly(EMAIL);
        assertThat(email.getFrom()).as("from").isEqualTo(SENDER);
        assertThat(email.getText()).as("text").contains(RESET_PAGE + "?token=" + TOKEN);
    }

    @Test
    void shouldTellForHowManyMinutesTheLinkIsValid() {
        // given: not the default 10, to show that the text follows the setting
        PasswordResetMailer mailer = mailerWithLinksValidFor(Duration.ofMinutes(15));

        // when
        mailer.send(LINK);

        // then
        assertThat(sentEmail().getText()).as("text").contains("within 15 minutes");
    }

    // --- when it cannot be sent ---

    @Test
    void shouldLogOnlyTheUserIdWhenTheMailServerIsUnreachable(CapturedOutput output) {
        // given
        givenSendingFailsWith(unreachableMailServer(sentMessage()));

        // when
        sendFailsQuietly();

        // then
        assertLoggedAnErrorNamingOnlyTheUser(output);
    }

    @Test
    void shouldLogOnlyTheUserIdWhenTheMailServerRejectsTheRecipient(CapturedOutput output) {
        // given
        givenSendingFailsWith(rejectedRecipient(sentMessage()));

        // when
        sendFailsQuietly();

        // then
        assertLoggedAnErrorNamingOnlyTheUser(output);
    }

    @Test
    void shouldDescribeARejectedRecipientByTheClassesOfItsExceptionsOnly() {
        // given: the per-message exception, whose message quotes the server: "550 5.1.1 <user@test.local>: ..."
        MailException rejected = rejectedRecipient(sentMessage());

        // when
        String description = PasswordResetMailer.describe(rejected);

        // then: enough to tell a rejected recipient from a login or TLS failure, and nothing personal
        assertThat(description).as("description")
                .isEqualTo("MailSendException, SendFailedException, SMTPAddressFailedException");
    }

    @Test
    void shouldDescribeAFailureWithCausesByTheClassesOfTheWholeChain() {
        // given
        MailException failedLogin = new MailAuthenticationException("535 5.7.8 Authentication failed for " + EMAIL,
                new MessagingException("535 5.7.8 Authentication failed for " + EMAIL));

        // when
        String description = PasswordResetMailer.describe(failedLogin);

        // then
        assertThat(description).as("description").isEqualTo("MailAuthenticationException, MessagingException");
    }

    // --- helpers ---

    private PasswordResetMailer mailerWithLinksValidFor(Duration ttl) {
        return new PasswordResetMailer(mailSender, new PasswordResetProperties(RESET_PAGE, ttl, SENDER));
    }

    /** The message the mailer sends for {@link #LINK}, which a failure carries along. */
    private static SimpleMailMessage sentMessage() {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setTo(EMAIL);
        message.setText(RESET_PAGE + "?token=" + TOKEN);
        return message;
    }

    /** As JavaMailSenderImpl fails when it cannot connect: the exception also carries the message, token included. */
    private static MailException unreachableMailServer(SimpleMailMessage message) {
        MessagingException cause = new MessagingException("Couldn't connect to host, port: mail.example, 25");
        return new MailSendException("Mail server connection failed", cause, Map.<Object, Exception>of(message, cause));
    }

    /**
     * As JavaMailSenderImpl fails when the mail server refuses the recipient. Angus Mail makes the server's reply the
     * exception's message, and servers name the address in it, e.g. Postfix: "550 5.1.1 &lt;address&gt;: Recipient
     * address rejected". It is reported per message, not as a cause.
     */
    private static MailException rejectedRecipient(SimpleMailMessage message) {
        try {
            InternetAddress recipient = new InternetAddress(EMAIL);
            SMTPAddressFailedException rejected = new SMTPAddressFailedException(recipient, "RCPT TO:<" + EMAIL + ">",
                    550, "550 5.1.1 <" + EMAIL + ">: Recipient address rejected: User unknown in virtual mailbox table");
            SendFailedException failed = new SendFailedException("Invalid Addresses", rejected,
                    new Address[0], new Address[0], new Address[] {recipient});
            return new MailSendException(Map.<Object, Exception>of(message, failed));
        } catch (MessagingException notAnAddress) {
            throw new IllegalStateException(notAnAddress);
        }
    }

    private void givenSendingFailsWith(MailException failure) {
        doThrow(failure).when(mailSender).send(any(SimpleMailMessage.class));
    }

    /** Sends, on the background thread of the reset request in production, where nobody would catch a failure. */
    private void sendFailsQuietly() {
        PasswordResetMailer mailer = mailerWithLinksValidFor(Duration.ofMinutes(10));
        assertThatCode(() -> mailer.send(LINK)).as("sending").doesNotThrowAnyException();
    }

    /**
     * An error that says which user's email failed, so it can be looked into, but neither the token (whoever reads
     * the logs could reset the password) nor the email address (personal data in logs).
     */
    private static void assertLoggedAnErrorNamingOnlyTheUser(CapturedOutput output) {
        assertThat(output.getOut()).as("log")
                .containsPattern("ERROR.*Could not send the password reset email to user " + USER_ID);
        assertThat(output.getAll()).as("everything logged")
                .doesNotContain(TOKEN)
                .doesNotContain(EMAIL);
    }

    private SimpleMailMessage sentEmail() {
        ArgumentCaptor<SimpleMailMessage> email = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(email.capture());
        return email.getValue();
    }
}
