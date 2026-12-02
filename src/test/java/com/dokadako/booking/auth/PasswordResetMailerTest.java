package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

import java.time.Duration;
import java.util.Map;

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

import jakarta.mail.MessagingException;

/** The email itself; that it is sent after the commit, to a real SMTP server, is shown by PasswordResetIntegrationTest. */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class PasswordResetMailerTest {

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
        mailerWithLinksValidFor(Duration.ofMinutes(10)).send(new PasswordResetRequested(42L, EMAIL, TOKEN));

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
        mailer.send(new PasswordResetRequested(42L, EMAIL, TOKEN));

        // then
        assertThat(sentEmail().getText()).contains("within 15 minutes");
    }

    @Test
    void shouldLogAnErrorWithoutTheTokenWhenTheEmailCannotBeSent(CapturedOutput output) {
        // given
        givenTheMailServerIsUnreachable();
        PasswordResetMailer mailer = mailerWithLinksValidFor(Duration.ofMinutes(10));

        // when: on the async executor's thread, where nobody would catch it
        assertThatCode(() -> mailer.send(new PasswordResetRequested(42L, EMAIL, TOKEN)))
                .doesNotThrowAnyException();

        // then: anyone who can read the logs could use the token
        assertThat(output.getOut()).containsPattern("ERROR.*Could not send the password reset email to " + EMAIL);
        assertThat(output.getAll()).as("everything logged").doesNotContain(TOKEN);
    }

    // --- helpers ---

    private PasswordResetMailer mailerWithLinksValidFor(Duration ttl) {
        return new PasswordResetMailer(mailSender, new PasswordResetProperties(RESET_PAGE, ttl, SENDER));
    }

    /**
     * Fails as JavaMailSenderImpl does when it cannot connect: its exception also carries the email it could not
     * send, token included, so logging that exception carelessly would reveal the token.
     */
    private void givenTheMailServerIsUnreachable() {
        doAnswer(invocation -> {
            SimpleMailMessage email = invocation.getArgument(0);
            MessagingException cause = new MessagingException("Couldn't connect to host, port: mail.example, 25");
            throw new MailSendException("Mail server connection failed", cause, Map.<Object, Exception>of(email, cause));
        }).when(mailSender).send(any(SimpleMailMessage.class));
    }

    private SimpleMailMessage sentEmail() {
        ArgumentCaptor<SimpleMailMessage> email = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(email.capture());
        return email.getValue();
    }
}
