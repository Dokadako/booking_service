package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionTemplate;

import com.dokadako.booking.AbstractIntegrationTest;
import com.dokadako.booking.AllAtOnce;

/**
 * Once the failed logins from one client IP add up to 5, logins from it are refused with 429, even with the right
 * password. Failures are kept per (IP, email tried), so a successful login forgives only its own. Every test sends its
 * logins from an IP of its own, so the failures it counts are only its own (see "Client IPs" in AbstractIntegrationTest).
 */
class LoginThrottleIntegrationTest extends AbstractIntegrationTest {

    private static final String OK = HttpStatus.OK.toString();
    private static final String UNAUTHORIZED = HttpStatus.UNAUTHORIZED.toString();
    private static final String TOO_MANY_REQUESTS = HttpStatus.TOO_MANY_REQUESTS.toString();

    @Autowired
    private AdvisoryLocks advisoryLocks;

    @Autowired
    private TransactionTemplate transactions;

    /** A refusal that waited for the IP's lock would take until lock_timeout, 2 s in tests. */
    private static final Duration REFUSED_WITHIN = Duration.ofSeconds(1);

    private final String clientIp = uniqueClientIp();

    // --- the limit ---

    @Test
    void shouldRefuseTheRightPasswordFromAnIpWithFiveFailures() throws Exception {
        // given
        String email = registerNewUser();
        failLoginsFrom(clientIp, email, 5);

        // when / then
        postLoginFrom(clientIp, email, REGISTERED_PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.detail").value(LoginThrottle.BLOCKED_MESSAGE));
    }

    @Test
    void shouldAddUpTheFailuresAgainstDifferentEmails() throws Exception {
        // given: guesses spread over several accounts, as when trying one password against many
        String email = registerNewUser();
        failLoginsFrom(clientIp, uniqueEmail(), 2);
        failLoginsFrom(clientIp, uniqueEmail(), 2);
        failLoginsFrom(clientIp, uniqueEmail(), 1);

        // when / then
        postLoginFrom(clientIp, email, REGISTERED_PASSWORD)
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void shouldLetOtherIpsLogInWhileOneIsBlocked() throws Exception {
        // given
        String email = registerNewUser();
        failLoginsFrom(clientIp, email, 5);

        // when / then: the count is per IP, never per account
        postLoginFrom(uniqueClientIp(), email, REGISTERED_PASSWORD)
                .andExpect(status().isOk());
    }

    @Test
    void shouldCountAPasswordOfMoreThan72BytesAsAFailure() throws Exception {
        // given: no stored password is that long (see Passwords), so it is wrong without a password check
        String email = registerNewUser();

        // when
        postLoginFrom(clientIp, email, "a".repeat(73))
                .andExpect(status().isUnauthorized());

        // then
        assertThat(failuresCountedFor(clientIp, email)).as("failures counted for the email").isEqualTo(1);
    }

    // --- a successful login ---

    @Test
    void shouldNotLetALoginToOnesOwnAccountWipeOutFailuresAgainstAnother() throws Exception {
        // given: four guesses at someone else's password, then a login to one's own account, from the same IP
        String victim = registerNewUser();
        String attacker = registerNewUser();
        failLoginsFrom(clientIp, victim, 4);
        postLoginFrom(clientIp, attacker, REGISTERED_PASSWORD)
                .andExpect(status().isOk());

        // when: a fifth guess, still answered as a wrong password
        failLoginsFrom(clientIp, victim, 1);

        // then: the four guesses still count, so the IP is blocked now. When a successful login cleared the whole
        // IP, guessing four times, logging in and guessing again worked forever
        postLoginFrom(clientIp, attacker, REGISTERED_PASSWORD)
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void shouldForgiveOnlyTheFailuresOfTheEmailThatLoggedIn() throws Exception {
        // given: two typos of one's own password, and two guesses at another account
        String email = registerNewUser();
        String otherEmail = uniqueEmail();
        failLoginsFrom(clientIp, email, 2);
        failLoginsFrom(clientIp, otherEmail, 2);

        // when
        postLoginFrom(clientIp, email, REGISTERED_PASSWORD)
                .andExpect(status().isOk());

        // then
        assertThat(failuresCountedFor(clientIp, email)).as("failures counted for the email that logged in").isZero();
        assertThat(failuresCountedFor(clientIp, otherEmail)).as("failures counted for the other email").isEqualTo(2);
    }

    // --- which IP ---

    @Test
    void shouldCountAllIpv6AddressesOfOneNetworkTogether() throws Exception {
        // given: five failures from one address of a /64; one client usually has the whole network
        String network = uniqueIpv6Network();
        String email = registerNewUser();
        failLoginsFrom(network + "::1", email, 5);

        // when / then: another address of the same /64 is blocked too ...
        postLoginFrom(network + ":ffff:ffff:ffff:ffff", email, REGISTERED_PASSWORD)
                .andExpect(status().isTooManyRequests());
        // ... but not one of another /64
        postLoginFrom(uniqueIpv6Network() + "::1", email, REGISTERED_PASSWORD)
                .andExpect(status().isOk());
    }

    @Test
    void shouldCountIpv4WrittenAsIpv6AsTheSameIp() throws Exception {
        // given: five failures from an IPv4 client, as a dual-stack server reports it
        String email = registerNewUser();
        failLoginsFrom("::ffff:" + clientIp, email, 5);

        // when / then
        postLoginFrom(clientIp, email, REGISTERED_PASSWORD)
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void shouldNotTrustXForwardedForUnlessConfiguredForAProxy() throws Exception {
        // given: a blocked client claims another IP, in the header a reverse proxy would set
        String email = registerNewUser();
        failLoginsFrom(clientIp, email, 5);

        // when / then: FORWARD_HEADERS_STRATEGY is "none" by default, so the header cannot dodge the block
        mockMvc.perform(post("/api/auth/login")
                        .with(fromIp(clientIp))
                        .header("X-Forwarded-For", uniqueClientIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "%s"}
                                """.formatted(email, REGISTERED_PASSWORD)))
                .andExpect(status().isTooManyRequests());
    }

    // --- at the same moment ---

    @Test
    void shouldCheckOnlyFivePasswordsOfTenGuessesSentAtOnce() throws Exception {
        // given
        String email = registerNewUser();

        // when: ten wrong passwords from one IP, all released at the same moment
        List<String> answers = AllAtOnce.run(10,
                () -> outcomeOf(() -> postLoginFrom(clientIp, email, "wrong-password")).status());

        // then: each attempt was counted before its password was checked, so only five were checked
        assertThat(answers).as("answers").containsOnly(UNAUTHORIZED, TOO_MANY_REQUESTS);
        assertThat(Collections.frequency(answers, UNAUTHORIZED)).as("answered as a wrong password").isEqualTo(5);
        assertThat(failuresCountedFor(clientIp)).as("failures counted for the IP").isEqualTo(5);
    }

    @Test
    void shouldLetTheRightPasswordInWhenItTakesTheLastAttemptWhileOthersWait() throws Exception {
        // given: four failures against another account, one short of the limit
        String email = registerNewUser();
        String otherEmail = uniqueEmail();
        failLoginsFrom(clientIp, otherEmail, 4);

        // when: the right password and four more guesses arrive together, the right one first. Another transaction
        // holds the IP's lock, which counting an attempt takes, until all five wait for it
        Future<Outcome> rightPassword;
        List<Future<Outcome>> guesses = new ArrayList<>();
        try (HeldAdvisoryLock held = holdTheLoginLockOf(clientIp)) {
            rightPassword = sendInBackground(() -> postLoginFrom(clientIp, email, REGISTERED_PASSWORD));
            awaitConnectionsWaitingForALock("the right password waits to be counted", 1);
            for (int i = 0; i < 4; i++) {
                guesses.add(sendInBackground(() -> postLoginFrom(clientIp, otherEmail, "wrong-password")));
            }
            awaitConnectionsWaitingForALock("the guesses wait too", 5);
        }

        // then: the right password took the fifth attempt and got in; while its password was checked, the IP was
        // at its limit, so the guesses were refused unchecked
        assertThat(rightPassword.get(10, TimeUnit.SECONDS).status()).as("answer to the right password").isEqualTo(OK);
        for (Future<Outcome> guess : guesses) {
            assertThat(guess.get(10, TimeUnit.SECONDS).status()).as("answer to a guess").isEqualTo(TOO_MANY_REQUESTS);
        }
        // and its own attempt was forgiven afterwards, leaving the four failures against the other account
        assertThat(failuresCountedFor(clientIp)).as("failures counted for the IP").isEqualTo(4);
    }

    @Test
    void shouldRefuseABlockedIpWithoutWaitingForItsLock() throws Exception {
        // given: a blocked IP, whose lock another transaction holds, e.g. one of many requests of a flood from it
        String email = registerNewUser();
        failLoginsFrom(clientIp, email, 5);
        try (HeldAdvisoryLock held = holdTheLoginLockOf(clientIp)) {

            // when / then: refused at once. Waiting for the lock would hold a database connection that other users
            // need, until lock_timeout ended the wait after 2 s with a 503
            assertTimeoutPreemptively(REFUSED_WITHIN, () -> postLoginFrom(clientIp, email, REGISTERED_PASSWORD)
                    .andExpect(status().isTooManyRequests()));
        }
    }

    // --- helpers ---

    /** Holds the lock that counting an attempt from the IP takes, as LoginThrottle takes it, until closed. */
    private HeldAdvisoryLock holdTheLoginLockOf(String ip) throws Exception {
        return HeldAdvisoryLock.take(advisoryLocks, transactions, AdvisoryLocks.Kind.LOGIN_IP,
                ClientIps.key(ip).value());
    }

    /** The failures counted for the IP, over all emails tried from it. */
    private int failuresCountedFor(String ip) {
        return jdbcClient.sql("SELECT COALESCE(SUM(failures), 0) FROM failed_logins WHERE ip = ?")
                .param(ClientIps.key(ip).value())
                .query(Integer.class)
                .single();
    }

    /** The failures counted for one email tried from the IP; 0 when there are none. */
    private int failuresCountedFor(String ip, String email) {
        return jdbcClient.sql("SELECT failures FROM failed_logins WHERE ip = ? AND email_hash = ?")
                .params(ClientIps.key(ip).value(), Hashes.sha256(email))
                .query(Integer.class)
                .optional()
                .orElse(0);
    }
}
