package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import com.dokadako.booking.AbstractIntegrationTest;

/**
 * After 5 failed logins in a row from one client address, logins from it are refused with 429, even with the right
 * password. Every test sends its logins from an address of its own, so the failures it counts are only its own (see
 * "Client addresses" in AbstractIntegrationTest).
 */
class LoginThrottleIntegrationTest extends AbstractIntegrationTest {

    private static final String UNAUTHORIZED = HttpStatus.UNAUTHORIZED.toString();

    private final String address = uniqueAddress();

    @Test
    void shouldRefuseTheRightPasswordFromAnAddressWithFiveFailures() throws Exception {
        // given
        String email = registerNewUser();
        failLoginsFrom(address, email, 5);

        // when / then
        postLoginFrom(address, email, REGISTERED_PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.detail").value(LoginThrottle.BLOCKED));
    }

    @Test
    void shouldStartCountingFromZeroAfterASuccessfulLogin() throws Exception {
        // given: four failures, one short of the block, then the right password
        String email = registerNewUser();
        failLoginsFrom(address, email, 4);
        postLoginFrom(address, email, REGISTERED_PASSWORD)
                .andExpect(status().isOk());

        // when / then: the four no longer count, so five more failures are still answered as wrong passwords ...
        failLoginsFrom(address, email, 5);
        // ... and only now is the address blocked
        postLoginFrom(address, email, REGISTERED_PASSWORD)
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void shouldLetOtherAddressesLogInWhileOneIsBlocked() throws Exception {
        // given
        String email = registerNewUser();
        failLoginsFrom(address, email, 5);

        // when / then: the count is per address, never per account
        postLoginFrom(uniqueAddress(), email, REGISTERED_PASSWORD)
                .andExpect(status().isOk());
    }

    @Test
    void shouldNotTrustXForwardedForUnlessConfiguredForAProxy() throws Exception {
        // given: a blocked client claims another address, in the header a reverse proxy would set
        String email = registerNewUser();
        failLoginsFrom(address, email, 5);

        // when / then: FORWARD_HEADERS_STRATEGY is "none" by default, so the header cannot dodge the block
        mockMvc.perform(post("/api/auth/login")
                        .with(from(address))
                        .header("X-Forwarded-For", uniqueAddress())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "%s"}
                                """.formatted(email, REGISTERED_PASSWORD)))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void shouldCountAPasswordOfMoreThan72BytesAsAFailure() throws Exception {
        // given: no stored password is that long (see Passwords), so it is wrong without a password check
        String email = registerNewUser();

        // when
        postLoginFrom(address, email, "a".repeat(73))
                .andExpect(status().isUnauthorized());

        // then
        assertThat(failuresCountedFor(address)).isEqualTo(1);
    }

    @Test
    void shouldCountEveryOneOfTenFailuresThatArriveAtOnce() throws Exception {
        // given
        String email = registerNewUser();

        // when: ten wrong passwords at once. Another transaction holds the address's counter, so each failure, once
        // its password has been checked, waits to be counted; when all ten wait, that transaction ends and all ten
        // are counted at the same moment
        List<Future<Outcome>> failures = new ArrayList<>();
        try (OpenTransaction counterHeld = holdTheFailureCounterOf(address)) {
            for (int i = 0; i < 10; i++) {
                failures.add(sendInBackground(() -> postLoginFrom(address, email, "wrong-password")));
            }
            awaitConnectionsWaitingForALock("all ten failures wait to be counted", 10);
        }

        // then: none was lost, as one would be if two read the same count and both wrote count + 1
        assertThat(statusesOf(failures)).containsOnly(UNAUTHORIZED).hasSize(10);
        assertThat(failuresCountedFor(address)).isEqualTo(10);
    }

    // --- helpers ---

    /** The failed logins the database has counted for the address; 0 when it has none. */
    private int failuresCountedFor(String clientAddress) {
        return jdbcClient.sql("SELECT failures FROM failed_logins WHERE ip = ?")
                .param(clientAddress)
                .query(Integer.class)
                .optional()
                .orElse(0);
    }

    /**
     * Inserts the address's row of failed_logins without committing: the first failure would insert that row, so
     * every failure waits for this transaction to end. Rolled back on close, so the counter then starts from none.
     */
    private OpenTransaction holdTheFailureCounterOf(String clientAddress) throws SQLException {
        return runInOpenTransaction(
                "INSERT INTO failed_logins (ip, failures, last_failure_at) VALUES (?, 0, now())", clientAddress);
    }

    private static List<String> statusesOf(List<Future<Outcome>> outcomes) throws Exception {
        List<String> statuses = new ArrayList<>();
        for (Future<Outcome> outcome : outcomes) {
            statuses.add(outcome.get(10, TimeUnit.SECONDS).status());
        }
        return statuses;
    }
}
