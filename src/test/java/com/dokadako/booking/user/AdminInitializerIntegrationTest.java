package com.dokadako.booking.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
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
import com.dokadako.booking.MailpitContainer.Email;

/**
 * The admin of the test profile (admin@test.local) is created at startup; every test that calls adminToken() logs in
 * as it. These tests run the initializer again, as a restart with other settings would, for another email.
 * ADMIN_PASSWORD is only the password the admin starts with: it replaces the admin's password only with
 * ADMIN_PASSWORD_ROTATE, and each value only once, so a flag left on cannot undo a later password reset.
 * <p>
 * The values applied are kept for all admins together (applied_admin_passwords), so every test uses passwords of its
 * own ({@link #uniquePassword()}): a value one test applied would count as applied in the others.
 */
class AdminInitializerIntegrationTest extends AbstractIntegrationTest {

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

    private final String email = uniqueEmail();
    private final String firstPassword = uniquePassword();

    // --- without rotation ---

    @Test
    void shouldKeepTheAdminsPasswordWhenRestartedWithAnotherAdminPassword() throws Exception {
        // given: an admin created at an earlier start
        restartWith(email, firstPassword);
        String secondPassword = uniquePassword();

        // when: restarted with another ADMIN_PASSWORD, but not ADMIN_PASSWORD_ROTATE
        restartWith(email, secondPassword);

        // then
        login(email, firstPassword);
        postLogin(email, secondPassword)
                .andExpect(status().isUnauthorized());
    }

    // --- rotation ---

    @Test
    void shouldReplaceTheAdminsPasswordWhenRotatingToANewValue() throws Exception {
        // given
        restartWith(email, firstPassword);
        String secondPassword = uniquePassword();

        // when
        restartRotatingTo(email, secondPassword);

        // then: the new hash was written to the database, not only to the entity
        login(email, secondPassword);
        postLogin(email, firstPassword)
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldUseUpTheAdminsOpenResetLinksWhenRotating() throws Exception {
        // given: a reset link emailed to the admin, e.g. to someone who had taken over the mailbox
        restartWith(email, firstPassword);
        String token = requestResetAndReadToken(email);
        String secondPassword = uniquePassword();

        // when
        restartRotatingTo(email, secondPassword);

        // then: the link can no longer replace the rotated password
        postConfirmation(token, "password-from-the-old-link")
                .andExpect(status().isBadRequest());
        login(email, secondPassword);
    }

    @Test
    void shouldKeepAResetPasswordWhenTheFlagIsOnWithTheStartingPassword() throws Exception {
        // given: an admin created with ADMIN_PASSWORD, whose password was then reset
        restartWith(email, firstPassword);
        String passwordFromTheReset = resetThePasswordOf(email);

        // when: restarted with ADMIN_PASSWORD_ROTATE switched on, ADMIN_PASSWORD unchanged
        restartRotatingTo(email, firstPassword);

        // then: that value was applied once already, when the admin was created
        login(email, passwordFromTheReset);
        postLogin(email, firstPassword)
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldKeepALaterResetWhenTheFlagIsLeftOnAfterARotation() throws Exception {
        // given: an admin rotated to a new value, whose password was reset afterwards
        restartWith(email, firstPassword);
        String rotatedPassword = uniquePassword();
        restartRotatingTo(email, rotatedPassword);
        String passwordFromTheReset = resetThePasswordOf(email);

        // when: the next restart, with the flag still on and the same value
        restartRotatingTo(email, rotatedPassword);

        // then: the rotation happened once; the reset is not undone
        login(email, passwordFromTheReset);
        postLogin(email, rotatedPassword)
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldKeepAResetPasswordOfAnAdminCreatedBeforeAppliedPasswordsWereRecorded() throws Exception {
        // given: an admin of a deployment that predates applied_admin_passwords (V7). That version set the password to
        // ADMIN_PASSWORD on every start and recorded nothing. After upgrading, the admin's password was reset
        createdByTheVersionBeforeV7(email, firstPassword);
        restartWith(email, firstPassword);
        String passwordFromTheReset = resetThePasswordOf(email);

        // when: restarted with the flag on and the ADMIN_PASSWORD it had all along
        restartRotatingTo(email, firstPassword);

        // then: that value is not new, so the reset must not be undone
        login(email, passwordFromTheReset);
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
        new AdminInitializer(settings, userRepository, passwordEncoder, transactionTemplate, events, jdbcClient, clock)
                .afterSingletonsInstantiated();
    }

    /** An admin password no other test has used, at least 12 characters as AdminProperties requires. */
    private static String uniquePassword() {
        return "admin-" + UUID.randomUUID();
    }

    /** Stores the admin as the initializer did before V7: the user only, no applied value recorded. */
    private void createdByTheVersionBeforeV7(String email, String password) {
        transactionTemplate.executeWithoutResult(status -> userRepository.save(
                new User(email, passwordEncoder.encode(password), Role.ADMIN, Instant.now(clock))));
    }

    /** Resets the account's password through the emailed link, as its owner would; returns the new password. */
    private String resetThePasswordOf(String email) throws Exception {
        String newPassword = uniquePassword();
        postConfirmation(requestResetAndReadToken(email), newPassword)
                .andExpect(status().isNoContent());
        return newPassword;
    }

    /** Requests a password reset from an IP of its own, waits for the email and returns its link's token. */
    private String requestResetAndReadToken(String email) throws Exception {
        int emailsBefore = MAILPIT.emailsTo(email).size();
        mockMvc.perform(post("/api/auth/password-reset")
                        .with(fromIp(uniqueClientIp()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s"}
                                """.formatted(email)))
                .andExpect(status().isAccepted());
        Email sent = await("reset email to " + email)
                .atMost(Duration.ofSeconds(10))
                .until(() -> MAILPIT.emailsTo(email), hasSize(emailsBefore + 1))
                .getLast();
        Matcher token = Pattern.compile("\\?token=(\\S+)").matcher(sent.text());
        assertThat(token.find()).as("the email has a reset link: %s", sent.text()).isTrue();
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
