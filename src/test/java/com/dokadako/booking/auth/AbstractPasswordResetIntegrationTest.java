package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import com.dokadako.booking.AbstractIntegrationTest;
import com.dokadako.booking.MailpitContainer.Email;

/**
 * What the password reset tests share. A reset request is processed after the response, in the background (see
 * "Background work" in AbstractIntegrationTest): tests wait for a link or an email that must come, and before
 * checking that one did not come, they wait until all background work has finished. Every test sends its requests
 * from an IP of its own, {@link #clientIp}, because reset requests and emails are limited, and logins blocked, per IP
 * (see "Client IPs" in AbstractIntegrationTest).
 */
abstract class AbstractPasswordResetIntegrationTest extends AbstractIntegrationTest {

    /** The answer to every reset request, spelled out so that changing it is a deliberate decision. */
    static final String SAME_ANSWER_FOR_EVERY_EMAIL =
            "If an account exists for this email, we have sent it a link to reset the password.";

    static final String NEW_PASSWORD = "new-password-456";

    static final String ACCEPTED = HttpStatus.ACCEPTED.toString();
    static final String NO_CONTENT = HttpStatus.NO_CONTENT.toString();
    static final String BAD_REQUEST = HttpStatus.BAD_REQUEST.toString();

    /** Links and emails appear here within milliseconds; the margin is for a slow machine. */
    static final Duration DONE_WITHIN = Duration.ofSeconds(10);

    @Autowired
    PasswordResetProperties properties;

    @Autowired
    private AdvisoryLocks advisoryLocks;

    @Autowired
    private TransactionTemplate transactions;

    /** This test's own IP. */
    final String clientIp = uniqueClientIp();

    // --- requests ---

    /** Sends a reset request from this test's IP; the caller checks the response. */
    ResultActions postPasswordReset(String email) throws Exception {
        return postPasswordResetFrom(clientIp, email);
    }

    ResultActions postPasswordResetFrom(String ip, String email) throws Exception {
        return mockMvc.perform(post("/api/auth/password-reset")
                .with(fromIp(ip))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s"}
                        """.formatted(email)));
    }

    /** Requests a reset and expects the answer every reset request gets, whatever happens behind it. */
    void requestReset(String email) throws Exception {
        requestResetFrom(clientIp, email);
    }

    void requestResetFrom(String ip, String email) throws Exception {
        postPasswordResetFrom(ip, email)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.message").value(SAME_ANSWER_FOR_EVERY_EMAIL));
    }

    /** Requests a reset, waits for its email and returns the token of the link in it. */
    String requestResetAndReadToken(String email) throws Exception {
        int emailsBefore = MAILPIT.emailsTo(email).size();
        requestReset(email);
        return tokenIn(awaitEmailsTo(email, emailsBefore + 1).getLast());
    }

    /** Sends the token of a link with a new password, from this test's IP; the caller checks the response. */
    ResultActions postConfirmation(String token, String newPassword) throws Exception {
        return postConfirmationFrom(clientIp, token, newPassword);
    }

    ResultActions postConfirmationFrom(String ip, String token, String newPassword) throws Exception {
        return mockMvc.perform(post("/api/auth/password-reset/confirm")
                .with(fromIp(ip))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"token": "%s", "newPassword": "%s"}
                        """.formatted(token, newPassword)));
    }

    /** Fails 5 logins from the IP, for an unknown account, and checks that its logins are refused now. */
    void blockLoginsFrom(String ip) throws Exception {
        failLoginsFrom(ip, uniqueEmail(), 5);
        postLoginFrom(ip, uniqueEmail(), "any-password")
                .andExpect(status().isTooManyRequests());
    }

    // --- emails ---

    /** Waits until exactly this many emails to the email address have arrived; returns them, oldest first. */
    List<Email> awaitEmailsTo(String email, int count) {
        return await("%d email(s) to %s".formatted(count, email))
                .atMost(DONE_WITHIN)
                .until(() -> MAILPIT.emailsTo(email), hasSize(count));
    }

    /** The token of the reset link in the email: what follows "?token=" after the reset page's URL. */
    String tokenIn(Email email) {
        Matcher link = Pattern.compile(Pattern.quote(properties.url() + "?token=") + "(\\S+)").matcher(email.text());
        assertThat(link.find()).as("the email has a reset link: %s", email.text()).isTrue();
        return link.group(1);
    }

    // --- the database ---

    /** The links stored for the account, used or not. */
    long linksStoredFor(String email) {
        return jdbcClient.sql("""
                        SELECT COUNT(*) FROM password_reset_tokens
                        WHERE user_id = (SELECT id FROM users WHERE email = ?)""")
                .param(email)
                .query(Long.class)
                .single();
    }

    /** Waits until this many links are stored for the account; links are stored in the background. */
    void awaitLinksStoredFor(String email, long count) {
        await("%d link(s) stored for %s".formatted(count, email))
                .atMost(DONE_WITHIN)
                .until(() -> linksStoredFor(email) == count);
    }

    /** The links requested from the IP, or from its IPv6 network, for any account. */
    long linksRequestedFrom(String ip) {
        return jdbcClient.sql("SELECT COUNT(*) FROM password_reset_tokens WHERE requested_from_ip = ?")
                .param(ClientIps.key(ip).value())
                .query(Long.class)
                .single();
    }

    /**
     * Stores links as if requested from the IP a minute ago, all for one account of their own. For caps the API
     * cannot reach within a test: each IP may send only 5 reset requests a minute (ResetRequestLimiter).
     */
    void storeLinksRequestedFrom(String ip, int count) throws Exception {
        String earlierAccount = registerNewUser();
        jdbcClient.sql("""
                        INSERT INTO password_reset_tokens
                            (user_id, token_hash, requested_from_ip, created_at, expires_at)
                        SELECT u.id, encode(sha256(gen_random_uuid()::text::bytea), 'hex'), ?,
                               now() - INTERVAL '1 minute', now() + INTERVAL '9 minutes'
                        FROM users u CROSS JOIN generate_series(1, ?)
                        WHERE u.email = ?""")
                .params(ClientIps.key(ip).value(), count, earlierAccount)
                .update();
    }

    /**
     * Holds one of the application's advisory locks, as {@link AdvisoryLocks} takes it, until closed; e.g.
     * {@code holdTheLock(Kind.RESET_IP, ClientIps.key(clientIp).value())}, the first lock processing a reset request takes.
     */
    HeldAdvisoryLock holdTheLock(AdvisoryLocks.Kind kind, String key) throws Exception {
        return HeldAdvisoryLock.take(advisoryLocks, transactions, kind, key);
    }

    /**
     * Holds the accounts' row locks. Saving a new link checks, with a lock of its own on the account's row, that the
     * account exists (foreign key), so a reset request waits there at the latest: after it has counted the recent
     * links.
     */
    OpenTransaction lockTheAccountsInOpenTransaction(List<String> emails) throws SQLException {
        return runInOpenTransaction("SELECT id FROM users WHERE email = ANY (?) FOR UPDATE",
                (Object) emails.toArray(String[]::new));
    }

    /** Holds the links' row locks, the ones confirming a link takes. */
    OpenTransaction lockTheLinksInOpenTransaction(String... tokens) throws SQLException {
        String[] hashes = Arrays.stream(tokens).map(Hashes::sha256).toArray(String[]::new);
        return runInOpenTransaction(
                "SELECT id FROM password_reset_tokens WHERE token_hash = ANY (?) FOR NO KEY UPDATE", (Object) hashes);
    }
}
