package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import com.dokadako.booking.MailpitContainer.Email;

/** Asking for a reset link: who is emailed, how often, what is stored, and that the answer does not wait. */
class PasswordResetRequestIntegrationTest extends AbstractPasswordResetIntegrationTest {

    /** A request processed before it is answered would wait for a held lock until lock_timeout, 2 s in tests. */
    private static final Duration ANSWERED_WITHIN = Duration.ofSeconds(1);

    @Autowired
    private Clock clock;

    // --- who is emailed ---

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
        assertThat(answerForUnknown).as("answer for the unknown email").isEqualTo(answerForRegistered);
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

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"not-an-email", ""})
    void shouldRejectARequestWithoutAValidEmail(String email) throws Exception {
        postPasswordReset(email)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.email").exists());
    }

    // --- hourly caps ---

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
    void shouldNotCountLinksRequestedMoreThanAnHourAgoTowardsTheAccountsCap() throws Exception {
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
    void shouldEmailAtMostTenTimesAnHourForRequestsFromOneIp() throws Exception {
        // given: nine links requested from this test's IP within the hour
        storeLinksRequestedFrom(clientIp, 9);
        String tenth = registerNewUser();
        String eleventh = registerNewUser();

        // when: two more accounts ask from the same IP, one after the other
        requestReset(tenth);
        awaitEmailsTo(tenth, 1);
        requestReset(eleventh);

        // then: the tenth was emailed (above); once processed, the eleventh has neither a link nor an email
        awaitBackgroundTasksFinished();
        assertThat(linksStoredFor(eleventh)).as("links stored for the eleventh").isZero();
        assertThat(MAILPIT.emailsTo(eleventh)).as("emails to the eleventh").isEmpty();
    }

    @Test
    void shouldCountAllIpv6AddressesOfOneNetworkTowardsTheIpsCap() throws Exception {
        // given: ten links requested from one address of a /64
        String network = uniqueIpv6Network();
        storeLinksRequestedFrom(network + "::1", 10);
        String email = registerNewUser();

        // when: another address of the same /64 asks
        requestResetFrom(network + "::2", email);

        // then
        awaitBackgroundTasksFinished();
        assertThat(linksStoredFor(email)).as("links stored").isZero();
    }

    // --- requests per minute ---

    @Test
    void shouldNotProcessASixthRequestFromOneIpWithinAMinute() throws Exception {
        // given: six accounts
        List<String> accounts = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            accounts.add(registerNewUser());
        }
        awaitAMinuteWithTimeLeft(Duration.ofSeconds(5));

        // when: one request for each, from this test's IP, all within that minute
        for (String email : accounts) {
            requestReset(email);
        }

        // then: the first five are emailed; the sixth was answered the same, but never processed
        for (String email : accounts.subList(0, 5)) {
            awaitEmailsTo(email, 1);
        }
        awaitBackgroundTasksFinished();
        String sixth = accounts.get(5);
        assertThat(linksStoredFor(sixth)).as("links stored for the sixth").isZero();
        assertThat(MAILPIT.emailsTo(sixth)).as("emails to the sixth").isEmpty();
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
                .isEqualTo(Hashes.sha256(token));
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
        assertThat(validityOfTheLinkOf(email)).as("validity of the link").isEqualTo(Duration.ofMinutes(10));
    }

    // --- the answer does not wait ---

    @Test
    void shouldAnswerBeforeTheRequestHasBeenProcessed() throws Exception {
        // given: another transaction holds the lock that processing a request from this IP takes first
        String email = registerNewUser();
        try (HeldAdvisoryLock held = holdTheLock(AdvisoryLocks.Kind.RESET_IP, ClientIps.key(clientIp).value())) {

            // when / then: answered at once ...
            assertTimeoutPreemptively(ANSWERED_WITHIN, () -> requestReset(email));
            // ... while the request still waits to be processed
            awaitConnectionsWaitingForALock("the request waits for its IP's lock", 1);
            assertThat(backgroundTasks.unfinished()).as("unfinished background tasks").isPositive();
            assertThat(linksStoredFor(email)).as("links stored so far").isZero();
        }

        // then: once the lock is free, the request is processed after all
        awaitEmailsTo(email, 1);
    }

    // --- helpers ---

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

    /**
     * Waits, if needed, for the next minute of the application's clock, so that at least this much of the current
     * minute is left. ResetRequestLimiter counts per minute: a burst begun a moment before a minute ends would be
     * counted in two minutes.
     */
    private void awaitAMinuteWithTimeLeft(Duration needed) {
        await("a minute with %s left".formatted(needed))
                .atMost(needed.plusSeconds(1))
                .until(() -> 60_000 - clock.millis() % 60_000 >= needed.toMillis());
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
}
