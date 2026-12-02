package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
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
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import jakarta.mail.Address;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.InternetAddress;

/** The email itself; that it is sent after the commit, to a real SMTP server, is shown by PasswordResetIntegrationTest. */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class PasswordResetMailerTest {

    private static final long USER_ID = 42L;
    private static final String EMAIL = "user@test.local";

    /** 43 URL-safe characters, as PasswordResetService makes them. */
    private static final String TOKEN = "q3Ny-Vb9_xKp2LmZt8WcR4hJd6FsYa1E0uGiNoTbQe7";

    private static final String RESET_PAGE = "https://booking.example/reset-password";
    private static final String SENDER = "no-reply@booking.example";

    @Mock
    private JavaMailSender mailSender;

    @Test
    void shouldEmailTheLinkWithTheTokenToTheAccount() {
        // when
        mailerWithLinksValidFor(Duration.ofMinutes(10)).send(new PasswordResetRequested(USER_ID, EMAIL, TOKEN));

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
        mailer.send(new PasswordResetRequested(USER_ID, EMAIL, TOKEN));

        // then
        assertThat(sentEmail().getText()).contains("within 15 minutes");
    }

    @Test
    void shouldLogOnlyTheUserIdWhenTheMailServerIsUnreachable(CapturedOutput output) {
        // given
        givenTheMailServerIsUnreachable();

        // when
        sendFailsQuietly();

        // then
        assertLoggedAnErrorNamingOnlyTheUser(output);
    }

    @Test
    void shouldLogOnlyTheUserIdWhenTheMailServerRejectsTheRecipient(CapturedOutput output) {
        // given
        givenTheMailServerRejectsTheRecipient();

        // when
        sendFailsQuietly();

        // then
        assertLoggedAnErrorNamingOnlyTheUser(output);
    }

    // --- helpers ---

    private PasswordResetMailer mailerWithLinksValidFor(Duration ttl) {
        return new PasswordResetMailer(mailSender, new PasswordResetProperties(RESET_PAGE, ttl, SENDER));
    }

    /** Sends, on the background thread of the reset request in production, where nobody would catch a failure. */
    private void sendFailsQuietly() {
        PasswordResetMailer mailer = mailerWithLinksValidFor(Duration.ofMinutes(10));
        assertThatCode(() -> mailer.send(new PasswordResetRequested(USER_ID, EMAIL, TOKEN)))
                .doesNotThrowAnyException();
    }

    /**
     * An error that says which user's email failed, so it can be looked into, but neither the token (whoever reads
     * the logs could reset the password) nor the email address (personal data in logs).
     */
    private static void assertLoggedAnErrorNamingOnlyTheUser(CapturedOutput output) {
        assertThat(output.getOut())
                .containsPattern("ERROR.*Could not send the password reset email to user " + USER_ID);
        assertThat(output.getAll()).as("everything logged")
                .doesNotContain(TOKEN)
                .doesNotContain(EMAIL);
    }

    /**
     * Fails as JavaMailSenderImpl does when it cannot connect: its exception also carries the email it could not
     * send, token and address included, so logging that exception carelessly would reveal both.
     */
    private void givenTheMailServerIsUnreachable() {
        doAnswer(invocation -> {
            SimpleMailMessage email = invocation.getArgument(0);
            MessagingException cause = new MessagingException("Couldn't connect to host, port: mail.example, 25");
            throw new MailSendException("Mail server connection failed", cause, Map.<Object, Exception>of(email, cause));
        }).when(mailSender).send(any(SimpleMailMessage.class));
    }

    /**
     * Fails as JavaMailSenderImpl does when the mail server refuses the recipient. The server's answer becomes the
     * message of Angus Mail's exception, and servers name the address in it, e.g. Postfix: "550 5.1.1
     * &lt;address&gt;: Recipient address rejected: User unknown in virtual mailbox table".
     */
    private void givenTheMailServerRejectsTheRecipient() {
        doAnswer(invocation -> {
            SimpleMailMessage email = invocation.getArgument(0);
            InternetAddress recipient = new InternetAddress(EMAIL);
            SMTPAddressFailedException rejected = new SMTPAddressFailedException(recipient, "RCPT TO:<" + EMAIL + ">",
                    550, "550 5.1.1 <" + EMAIL + ">: Recipient address rejected: User unknown in virtual mailbox table");
            SendFailedException failed = new SendFailedException("Invalid Addresses", rejected,
                    new Address[0], new Address[0], new Address[] {recipient});
            throw new MailSendException(Map.<Object, Exception>of(email, failed));
        }).when(mailSender).send(any(SimpleMailMessage.class));
    }

    private SimpleMailMessage sentEmail() {
        ArgumentCaptor<SimpleMailMessage> email = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(email.capture());
        return email.getValue();
    }
}
