package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.dokadako.booking.AbstractIntegrationTest;
import com.dokadako.booking.MailpitContainer.Email;

/**
 * Password reset by an emailed one-time link. A reset request is processed after the response, in the background
 * (see "Background work" in AbstractIntegrationTest): tests wait for a link or an email that must come, and before
 * checking that one did not come, they wait until all background work has finished. Every test sends its requests
 * from an address of its own, because reset emails are capped and logins blocked per address (see "Client addresses").
 */
class PasswordResetIntegrationTest extends AbstractIntegrationTest {

    /** The answer to every reset request, spelled out so that changing it is a deliberate decision. */
    private static final String SAME_ANSWER_FOR_EVERY_EMAIL =
            "If an account exists for this email, we have sent it a link to reset the password.";

    private static final String NEW_PASSWORD = "new-password-456";

    /** "é": one character, two bytes in UTF-8. */
    private static final String TWO_BYTE_CHARACTER = "é";

    private static final String ACCEPTED = HttpStatus.ACCEPTED.toString();
    private static final String NO_CONTENT = HttpStatus.NO_CONTENT.toString();
    private static final String BAD_REQUEST = HttpStatus.BAD_REQUEST.toString();

    /** Links and emails appear here within milliseconds; the margin is for a slow machine. */
    private static final Duration DONE_WITHIN = Duration.ofSeconds(10);

    /** A request processed before it is answered would wait for a held lock until lock_timeout, 2 s in tests. */
    private static final Duration ANSWERED_WITHIN = Duration.ofSeconds(1);

    @Autowired
    private PasswordResetProperties properties;

    private final String address = uniqueAddress();

    // --- requesting a link ---

    @Test
    void shouldEmailALinkWithA43CharacterTokenToARegisteredAccount() throws Exception {
        // given
        String email = registerNewUser();

        // when
        requestReset(email);

        // then
        Email sent = awaitEmailsTo(email, 1).getFirst();
        assertThat(sent.from()).as("from").isEqualTo(properties.mailFrom());
        assertThat(sent.subject()).as("subject").isEqualTo("Reset your Booking Service password");
        assertThat(sent.text()).as("text").contains("within 10 minutes");
        // 32 random bytes in URL-safe Base64 without padding
        assertThat(tokenIn(sent)).as("token").matches("[A-Za-z0-9_-]{43}");
    }

    @Test
    void shouldAnswerAnUnknownEmailExactlyLikeARegisteredOneButEmailNobody() throws Exception {
        // given
        String registered = registerNewUser();
        String unknown = uniqueEmail();

        // when
        String answerForRegistered = acceptedAnswerTo(registered);
        String answerForUnknown = acceptedAnswerTo(unknown);

        // then: the answer does not reveal which of the two is registered ...
        assertThat(answerForUnknown).isEqualTo(answerForRegistered);
        // ... but once both requests have been processed, only the registered account has an email
        awaitBackgroundTasksFinished();
        assertThat(MAILPIT.emailsTo(registered)).as("emails to the registered account").hasSize(1);
        assertThat(MAILPIT.emailsTo(unknown)).as("emails to the unknown one").isEmpty();
    }

    @Test
    void shouldEmailTheAccountWhenItsEmailIsTypedInCapitals() throws Exception {
        // given
        String email = registerNewUser();

        // when
        requestReset(email.toUpperCase(Locale.ROOT));

        // then: sent to the address as registered
        awaitEmailsTo(email, 1);
    }

    @Test
    void shouldEmailAnAccountAtMostThreeTimesAnHour() throws Exception {
        // given: three links requested and emailed
        String email = registerNewUser();
        requestResetTimes(3, email);
        awaitEmailsTo(email, 3);

        // when: a fourth, answered as always
        requestReset(email);

        // then: once it has been processed, neither a fourth link nor a fourth email
        awaitBackgroundTasksFinished();
        assertThat(linksStoredFor(email)).as("links stored").isEqualTo(3);
        assertThat(MAILPIT.emailsTo(email)).as("emails").hasSize(3);
    }

    @Test
    void shouldNotCountLinksRequestedMoreThanAnHourAgoTowardsTheAccountsLimit() throws Exception {
        // given: three links, requested 61 minutes ago
        String email = registerNewUser();
        requestResetTimes(3, email);
        awaitEmailsTo(email, 3);
        moveTheLinksBack(email, "61 minutes");

        // when
        requestReset(email);

        // then
        awaitEmailsTo(email, 4);
    }

    @Test
    void shouldEmailAtMostTenTimesAnHourForRequestsFromOneAddress() throws Exception {
        // given: ten accounts, each emailed a link requested from this test's address
        List<String> tenAccounts = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tenAccounts.add(registerNewUser());
        }
        for (String email : tenAccounts) {
            requestReset(email);
        }
        tenAccounts.forEach(email -> awaitEmailsTo(email, 1));
        String eleventh = registerNewUser();

        // when: an eleventh account, from the same address
        requestReset(eleventh);

        // then: once it has been processed, no link and no email for it
        awaitBackgroundTasksFinished();
        assertThat(linksStoredFor(eleventh)).as("links stored").isZero();
        assertThat(MAILPIT.emailsTo(eleventh)).as("emails").isEmpty();
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"not-an-email", ""})
    void shouldRejectARequestWithoutAValidEmail(String email) throws Exception {
        postPasswordReset(email)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.email").exists());
    }

    // --- the stored link ---

    @Test
    void shouldStoreOnlyTheSha256HashOfTheToken() throws Exception {
        // given
        String email = registerNewUser();

        // when
        String token = requestResetAndReadToken(email);

        // then: someone who can read the table cannot use the link
        assertThat(storedTokenHashOf(email)).as("token_hash")
                .matches("[0-9a-f]{64}")
                .isEqualTo(sha256Hex(token));
        assertThat(storedLinksContaining(token)).as("stored links with the token in any column").isZero();
    }

    @Test
    void shouldMakeTheLinkValidForTenMinutes() throws Exception {
        // given
        String email = registerNewUser();

        // when
        requestReset(email);

        // then
        awaitLinksStoredFor(email, 1);
        assertThat(validityOfTheLinkOf(email)).isEqualTo(Duration.ofMinutes(10));
    }

    // --- using a link ---

    @Test
    void shouldSetTheNewPasswordWithTheEmailedLink() throws Exception {
        // given
        String email = registerNewUser();
        String token = requestResetAndReadToken(email);

        // when
        postConfirmation(token, NEW_PASSWORD)
                .andExpect(status().isNoContent());

        // then
        postLoginFrom(address, email, NEW_PASSWORD)
                .andExpect(status().isOk());
        postLoginFrom(address, email, REGISTERED_PASSWORD)
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldRejectALinkThatHasBeenUsed() throws Exception {
        // given
        String email = registerNewUser();
        String token = requestResetAndReadToken(email);
        postConfirmation(token, NEW_PASSWORD)
                .andExpect(status().isNoContent());

        // when / then
        postConfirmation(token, "another-new-password")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(PasswordResetService.INVALID_LINK));
        // and the password stays the one set first
        postLoginFrom(address, email, NEW_PASSWORD)
                .andExpect(status().isOk());
    }

    @Test
    void shouldRejectAnExpiredLink() throws Exception {
        // given: a link that expired a minute ago
        String email = registerNewUser();
        String token = requestResetAndReadToken(email);
        expireTheLinksOf(email);

        // when / then
        postConfirmation(token, NEW_PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(PasswordResetService.INVALID_LINK));
        // and the password has not changed
        postLoginFrom(address, email, REGISTERED_PASSWORD)
                .andExpect(status().isOk());
    }

    @Test
    void shouldRejectATokenThatNoEmailContained() throws Exception {
        postConfirmation("made-up-token-that-no-email-contained", NEW_PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(PasswordResetService.INVALID_LINK));
    }

    @Test
    void shouldUseUpTheAccountsOtherLinksWhenOneIsUsed() throws Exception {
        // given: two emails, each with a link
        String email = registerNewUser();
        String firstLink = requestResetAndReadToken(email);
        String secondLink = requestResetAndReadToken(email);

        // when
        postConfirmation(firstLink, NEW_PASSWORD)
                .andExpect(status().isNoContent());

        // then: the other email can no longer change the password
        postConfirmation(secondLink, "another-new-password")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(PasswordResetService.INVALID_LINK));
    }

    @Test
    void shouldLeaveTheLinksOfOtherAccountsUsable() throws Exception {
        // given: a link each for two accounts; one of them is used
        String oneAccount = registerNewUser();
        String otherAccount = registerNewUser();
        String oneLink = requestResetAndReadToken(oneAccount);
        String otherLink = requestResetAndReadToken(otherAccount);
        postConfirmation(oneLink, NEW_PASSWORD)
                .andExpect(status().isNoContent());

        // when / then
        postConfirmation(otherLink, NEW_PASSWORD)
                .andExpect(status().isNoContent());
    }

    @Test
    void shouldUnblockTheAddressTheResetWasRequestedFromEvenWhenCompletedFromAnother() throws Exception {
        // given: a blocked address asks for a reset
        String email = registerNewUser();
        blockLoginsFrom(address);
        String token = requestResetAndReadToken(email);

        // when: the link is opened on another device, e.g. a phone on mobile data
        postConfirmationFrom(uniqueAddress(), token, NEW_PASSWORD)
                .andExpect(status().isNoContent());

        // then
        postLoginFrom(address, email, NEW_PASSWORD)
                .andExpect(status().isOk());
    }

    @Test
    void shouldLeaveOtherBlockedAddressesBlocked() throws Exception {
        // given: two blocked addresses; the reset is requested from this test's
        String email = registerNewUser();
        String otherBlockedAddress = uniqueAddress();
        blockLoginsFrom(address);
        blockLoginsFrom(otherBlockedAddress);
        String token = requestResetAndReadToken(email);

        // when
        postConfirmation(token, NEW_PASSWORD)
                .andExpect(status().isNoContent());

        // then: only the address the reset was requested from may log in again
        postLoginFrom(otherBlockedAddress, email, NEW_PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.detail").value(LoginThrottle.BLOCKED));
    }

    @Test
    void shouldRejectANewPasswordShorterThan8Characters() throws Exception {
        // given
        String token = requestResetAndReadToken(registerNewUser());

        // when / then
        postConfirmation(token, "7-chars")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.newPassword").exists());
    }

    @Test
    void shouldRejectANewPasswordOfMoreThan72Bytes() throws Exception {
        // given: 72 characters, but 73 bytes, more than BCrypt reads
        String token = requestResetAndReadToken(registerNewUser());

        // when / then
        postConfirmation(token, "a".repeat(71) + TWO_BYTE_CHARACTER)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.newPassword").value("must be at most 72 bytes"));
    }

    @Test
    void shouldAcceptANewPasswordOfExactly72Bytes() throws Exception {
        // given: 36 two-byte characters
        String email = registerNewUser();
        String token = requestResetAndReadToken(email);
        String password = TWO_BYTE_CHARACTER.repeat(36);

        // when
        postConfirmation(token, password)
                .andExpect(status().isNoContent());

        // then
        postLoginFrom(address, email, password)
                .andExpect(status().isOk());
    }

    @Test
    void shouldRejectATokenLongerThan100Characters() throws Exception {
        postConfirmation("a".repeat(101), NEW_PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.token").exists());
    }

    // --- at the same moment ---

    @Test
    void shouldAcceptOnlyOneOfTwoConfirmationsOfOneLinkSentAtOnce() throws Exception {
        // given: a link submitted twice at once, e.g. by a double click, with different passwords
        String email = registerNewUser();
        String token = requestResetAndReadToken(email);
        Request first = () -> postConfirmation(token, "first-new-password");
        Request second = () -> postConfirmation(token, "second-new-password");

        // when: both are waiting for the link's row lock before either can go on
        Outcomes outcomes = sendBothBehind(lockTheLinkInOpenTransaction(token), first, second);

        // then: the first sets its password; the second then finds the link used
        assertThat(outcomes.statuses()).containsExactly(NO_CONTENT, BAD_REQUEST);
        assertThat(outcomes.second().detail()).isEqualTo(PasswordResetService.INVALID_LINK);
        postLoginFrom(address, email, "first-new-password")
                .andExpect(status().isOk());
    }

    @Test
    void shouldEmailAnAccountAtMostThreeTimesAnHourEvenWhenRequestsArriveAtOnce() throws Exception {
        // given: an account, asked for from four addresses, so that only the account has the requests in common
        String email = registerNewUser();

        // when: the four requests at once. Another transaction holds the account's row, which saving a link needs
        // (foreign key): each request stops there at the latest, after it has counted the account's recent links.
        // When all four are waiting, that transaction ends
        List<Future<Outcome>> requests = new ArrayList<>();
        try (OpenTransaction accountHeld = lockTheAccountsInOpenTransaction(List.of(email))) {
            for (int i = 0; i < 4; i++) {
                String clientAddress = uniqueAddress();
                requests.add(sendInBackground(() -> postPasswordResetFrom(clientAddress, email)));
            }
            awaitConnectionsWaitingForALock("all four requests wait", 4);
        }

        // then: each is answered as always; once all have been processed, only three were sent a link
        assertAllAccepted(requests);
        awaitBackgroundTasksFinished();
        assertThat(linksStoredFor(email)).as("links stored for the account").isEqualTo(3);
        assertThat(MAILPIT.emailsTo(email)).as("emails to the account").hasSize(3);
    }

    @Test
    void shouldEmailAtMostTenTimesAnHourForRequestsFromOneAddressEvenWhenTheyArriveAtOnce() throws Exception {
        // given: nine links requested from this test's address in the last hour, and four other accounts
        storeLinksRequestedFrom(address, 9);
        List<String> fourAccounts = List.of(registerNewUser(), registerNewUser(), registerNewUser(), registerNewUser());

        // when: a request for each of the four at once, from this address. Another transaction holds the accounts'
        // rows, which saving a link needs (foreign key): each request stops there at the latest, after it has
        // counted the address's recent links. When all four are waiting, that transaction ends
        List<Future<Outcome>> requests = new ArrayList<>();
        try (OpenTransaction accountsHeld = lockTheAccountsInOpenTransaction(fourAccounts)) {
            for (String email : fourAccounts) {
                requests.add(sendInBackground(() -> postPasswordReset(email)));
            }
            awaitConnectionsWaitingForALock("all four requests wait", 4);
        }

        // then: each is answered as always; once all have been processed, only one of them was sent a link
        assertAllAccepted(requests);
        awaitBackgroundTasksFinished();
        assertThat(linksRequestedFrom(address)).as("links requested from the address").isEqualTo(10);
        assertThat(fourAccounts.stream().mapToInt(email -> MAILPIT.emailsTo(email).size()).sum())
                .as("emails to the four accounts").isEqualTo(1);
    }

    // --- answering before the work is done ---

    @Test
    void shouldAnswerBeforeTheRequestHasBeenProcessed() throws Exception {
        // given: another transaction holds the lock that processing a request from this address takes first
        String email = registerNewUser();
        try (OpenTransaction addressHeld = holdTheResetLockOf(address)) {

            // when / then: answered at once ...
            assertTimeoutPreemptively(ANSWERED_WITHIN, () -> requestReset(email));
            // ... while the request still waits to be processed
            awaitConnectionsWaitingForALock("the request waits for its address's lock", 1);
            assertThat(backgroundTasks.unfinished()).as("unfinished background tasks").isPositive();
            assertThat(linksStoredFor(email)).as("links stored so far").isZero();
        }

        // then: once the lock is free, the request is processed after all
        awaitEmailsTo(email, 1);
    }

    // --- helpers: requests ---

    /** Sends a reset request from this test's address; the caller checks the response. */
    private ResultActions postPasswordReset(String email) throws Exception {
        return postPasswordResetFrom(address, email);
    }

    private ResultActions postPasswordResetFrom(String clientAddress, String email) throws Exception {
        return mockMvc.perform(post("/api/auth/password-reset")
                .with(from(clientAddress))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s"}
                        """.formatted(email)));
    }

    /** Requests a reset and expects the answer every reset request gets, whatever happens behind it. */
    private void requestReset(String email) throws Exception {
        postPasswordReset(email)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.message").value(SAME_ANSWER_FOR_EVERY_EMAIL));
    }

    private void requestResetTimes(int times, String email) throws Exception {
        for (int i = 0; i < times; i++) {
            requestReset(email);
        }
    }

    /** Requests a reset, expects 202 and returns the whole body. */
    private String acceptedAnswerTo(String email) throws Exception {
        return postPasswordReset(email)
                .andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
    }

    /** Requests a reset, waits for its email and returns the token of the link in it. */
    private String requestResetAndReadToken(String email) throws Exception {
        int emailsBefore = MAILPIT.emailsTo(email).size();
        requestReset(email);
        return tokenIn(awaitEmailsTo(email, emailsBefore + 1).getLast());
    }

    /** Sends the token of a link with a new password, from this test's address; the caller checks the response. */
    private ResultActions postConfirmation(String token, String newPassword) throws Exception {
        return postConfirmationFrom(address, token, newPassword);
    }

    private ResultActions postConfirmationFrom(String clientAddress, String token, String newPassword)
            throws Exception {
        return mockMvc.perform(post("/api/auth/password-reset/confirm")
                .with(from(clientAddress))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"token": "%s", "newPassword": "%s"}
                        """.formatted(token, newPassword)));
    }

    private static void assertAllAccepted(List<Future<Outcome>> requests) throws Exception {
        for (Future<Outcome> request : requests) {
            assertThat(request.get(10, TimeUnit.SECONDS).status()).as("answer").isEqualTo(ACCEPTED);
        }
    }

    /** Fails 5 logins from the address, for an unknown account, and checks that its logins are refused now. */
    private void blockLoginsFrom(String clientAddress) throws Exception {
        failLoginsFrom(clientAddress, uniqueEmail(), 5);
        postLoginFrom(clientAddress, uniqueEmail(), "any-password")
                .andExpect(status().isTooManyRequests());
    }

    // --- helpers: emails ---

    /** Waits until exactly this many emails to the address have arrived; returns them, oldest first. */
    private List<Email> awaitEmailsTo(String email, int count) {
        return await("%d email(s) to %s".formatted(count, email))
                .atMost(DONE_WITHIN)
                .until(() -> MAILPIT.emailsTo(email), hasSize(count));
    }

    /** The token of the reset link in the email: what follows "?token=" after the reset page's URL. */
    private String tokenIn(Email email) {
        Matcher link = Pattern.compile(Pattern.quote(properties.url() + "?token=") + "(\\S+)").matcher(email.text());
        assertThat(link.find()).as("the email has a reset link: %s", email.text()).isTrue();
        return link.group(1);
    }

    // --- helpers: the database ---

    /** The links stored for the account, used or not. */
    private long linksStoredFor(String email) {
        return jdbcClient.sql("""
                        SELECT COUNT(*) FROM password_reset_tokens
                        WHERE user_id = (SELECT id FROM users WHERE email = ?)""")
                .param(email)
                .query(Long.class)
                .single();
    }

    /** Waits until this many links are stored for the account; links are stored in the background. */
    private void awaitLinksStoredFor(String email, long count) {
        await("%d link(s) stored for %s".formatted(count, email))
                .atMost(DONE_WITHIN)
                .until(() -> linksStoredFor(email) == count);
    }

    /** The links requested from the address, for any account. */
    private long linksRequestedFrom(String clientAddress) {
        return jdbcClient.sql("SELECT COUNT(*) FROM password_reset_tokens WHERE requested_from_ip = ?")
                .param(clientAddress)
                .query(Long.class)
                .single();
    }

    /** Stores links as if requested from the address a minute ago, all for one account of their own. */
    private void storeLinksRequestedFrom(String clientAddress, int count) throws Exception {
        String earlierAccount = registerNewUser();
        jdbcClient.sql("""
                        INSERT INTO password_reset_tokens
                            (user_id, token_hash, requested_from_ip, created_at, expires_at)
                        SELECT u.id, encode(sha256(gen_random_uuid()::text::bytea), 'hex'), ?,
                               now() - INTERVAL '1 minute', now() + INTERVAL '9 minutes'
                        FROM users u CROSS JOIN generate_series(1, ?)
                        WHERE u.email = ?""")
                .params(clientAddress, count, earlierAccount)
                .update();
    }

    private String storedTokenHashOf(String email) {
        return jdbcClient.sql("""
                        SELECT token_hash FROM password_reset_tokens
                        WHERE user_id = (SELECT id FROM users WHERE email = ?)""")
                .param(email)
                .query(String.class)
                .single();
    }

    /** Stored links that contain the text in any of their columns. */
    private long storedLinksContaining(String text) {
        return jdbcClient.sql("SELECT COUNT(*) FROM password_reset_tokens t WHERE strpos(t::text, ?) > 0")
                .param(text)
                .query(Long.class)
                .single();
    }

    /** How long the account's only link is valid from when it was requested. */
    private Duration validityOfTheLinkOf(String email) {
        return jdbcClient.sql("""
                        SELECT created_at, expires_at FROM password_reset_tokens
                        WHERE user_id = (SELECT id FROM users WHERE email = ?)""")
                .param(email)
                .query((row, rowNumber) -> Duration.between(
                        row.getObject("created_at", OffsetDateTime.class),
                        row.getObject("expires_at", OffsetDateTime.class)))
                .single();
    }

    /** Makes every link of the account expire a minute ago. */
    private void expireTheLinksOf(String email) {
        jdbcClient.sql("""
                        UPDATE password_reset_tokens SET expires_at = now() - INTERVAL '1 minute'
                        WHERE user_id = (SELECT id FROM users WHERE email = ?)""")
                .param(email)
                .update();
    }

    /** Moves the account's links back in time, as if requested that much earlier, e.g. "61 minutes". */
    private void moveTheLinksBack(String email, String interval) {
        jdbcClient.sql("""
                        UPDATE password_reset_tokens
                        SET created_at = created_at - CAST(? AS INTERVAL),
                            expires_at = expires_at - CAST(? AS INTERVAL)
                        WHERE user_id = (SELECT id FROM users WHERE email = ?)""")
                .params(interval, interval, email)
                .update();
    }

    /** Holds the link's row lock, the one confirming the link takes. */
    private OpenTransaction lockTheLinkInOpenTransaction(String token) throws SQLException {
        return runInOpenTransaction(
                "SELECT id FROM password_reset_tokens WHERE token_hash = ? FOR NO KEY UPDATE", sha256Hex(token));
    }

    /**
     * Holds the accounts' row locks. Saving a new link checks, with a lock of its own on the account's row, that the
     * account exists (foreign key), so a reset request waits there: after it has counted the recent links.
     */
    private OpenTransaction lockTheAccountsInOpenTransaction(List<String> emails) throws SQLException {
        return runInOpenTransaction("SELECT id FROM users WHERE email = ANY (?) FOR UPDATE",
                (Object) emails.toArray(String[]::new));
    }

    /**
     * Holds the advisory lock PasswordResetService.request takes first, on the requesting address (key 1 and the
     * address's hashtext), until the returned transaction is closed.
     */
    private OpenTransaction holdTheResetLockOf(String clientAddress) throws SQLException {
        return runInOpenTransaction("SELECT pg_advisory_xact_lock(1, hashtext(?))", clientAddress);
    }

    /** What PasswordResetService stores for a token, computed independently here. */
    private static String sha256Hex(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
