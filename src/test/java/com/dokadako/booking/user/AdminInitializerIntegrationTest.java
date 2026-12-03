package com.dokadako.booking.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import com.dokadako.booking.AbstractIntegrationTest;

/**
 * The admin of the test profile (admin@test.local) is created at startup; every test that calls adminToken() logs
 * in as it. These tests run the initializer again, as a restart with other settings would, for another email.
 * ADMIN_PASSWORD is only the starting password: an existing admin's password changes only with ADMIN_PASSWORD_ROTATE.
 */
class AdminInitializerIntegrationTest extends AbstractIntegrationTest {

    private static final String FIRST_PASSWORD = "first-admin-password";
    private static final String SECOND_PASSWORD = "second-admin-password";

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private TransactionTemplate transactionTemplate;

    /** The application's own, so the auth package's listeners hear the events, as after a real restart. */
    @Autowired
    private ApplicationEventPublisher events;

    @Autowired
    private Clock clock;

    @Test
    void shouldKeepTheAdminsPasswordWhenRestartedWithAnotherAdminPassword() throws Exception {
        // given: an admin created at an earlier start
        String email = uniqueEmail();
        restartWith(email, FIRST_PASSWORD);

        // when: restarted with another ADMIN_PASSWORD, but not ADMIN_PASSWORD_ROTATE
        restartWith(email, SECOND_PASSWORD);

        // then: a password changed by a reset is not undone by the next restart
        login(email, FIRST_PASSWORD);
        postLogin(email, SECOND_PASSWORD)
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldReplaceTheAdminsPasswordWhenRotating() throws Exception {
        // given
        String email = uniqueEmail();
        restartWith(email, FIRST_PASSWORD);

        // when
        restartRotatingTo(email, SECOND_PASSWORD);

        // then: the new hash was written to the database, not only to the entity
        login(email, SECOND_PASSWORD);
        postLogin(email, FIRST_PASSWORD)
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldUseUpTheAdminsOpenResetLinksWhenRotating() throws Exception {
        // given: a reset link emailed to the admin, e.g. to someone who had taken over the mailbox
        String email = uniqueEmail();
        restartWith(email, FIRST_PASSWORD);
        String token = requestResetAndReadToken(email);

        // when
        restartRotatingTo(email, SECOND_PASSWORD);

        // then: the link can no longer replace the rotated password
        postConfirmation(token, "password-from-the-old-link")
                .andExpect(status().isBadRequest());
        login(email, SECOND_PASSWORD);
    }

    // --- helpers ---

    /** Runs the initializer as a start of the application with these ADMIN_EMAIL and ADMIN_PASSWORD would. */
    private void restartWith(String email, String password) {
        restart(new AdminProperties(email, password, false));
    }

    /** As {@link #restartWith}, with ADMIN_PASSWORD_ROTATE=true as well. */
    private void restartRotatingTo(String email, String password) {
        restart(new AdminProperties(email, password, true));
    }

    private void restart(AdminProperties settings) {
        new AdminInitializer(settings, userRepository, passwordEncoder, transactionTemplate, events, clock)
                .afterSingletonsInstantiated();
    }

    /** Requests a password reset from an IP of its own, waits for the email and returns its link's token. */
    private String requestResetAndReadToken(String email) throws Exception {
        mockMvc.perform(post("/api/auth/password-reset")
                        .with(fromIp(uniqueClientIp()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s"}
                                """.formatted(email)))
                .andExpect(status().isAccepted());
        String text = await("the reset email to " + email)
                .atMost(Duration.ofSeconds(10))
                .until(() -> MAILPIT.emailsTo(email), hasSize(1))
                .getFirst().text();
        Matcher token = Pattern.compile("\\?token=(\\S+)").matcher(text);
        assertThat(token.find()).as("the email has a reset link: %s", text).isTrue();
        return token.group(1);
    }

    private ResultActions postConfirmation(String token, String newPassword) throws Exception {
        return mockMvc.perform(post("/api/auth/password-reset/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"token": "%s", "newPassword": "%s"}
                        """.formatted(token, newPassword)));
    }
}
