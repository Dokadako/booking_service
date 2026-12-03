package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import com.dokadako.booking.AbstractIntegrationTest;

/**
 * The daily cleanup of old failed logins and expired reset links. It runs here as the scheduler runs it, in one
 * transaction, with its clock fixed at the moment the test starts; the rows are dated relative to that moment. The
 * cleanup looks at the whole tables, but other tests never leave rows that old, so it only finds this test's.
 */
class LoginDataCleanupIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private PasswordResetTokenRepository tokenRepository;

    @Autowired
    private TransactionTemplate transactions;

    private final Instant now = Instant.now();

    private final String clientIp = uniqueClientIp();

    // --- failed logins ---

    @Test
    void shouldDeleteOldFailuresOfAnIpThatIsNotBlocked() {
        // given: two failures 31 days ago, none since
        storeFailures(clientIp, uniqueEmail(), 2, daysAgo(31));

        // when
        runTheCleanup();

        // then
        assertThat(failuresStoredFor(clientIp)).as("failures stored for the IP").isZero();
    }

    @Test
    void shouldKeepOldFailuresOfABlockedIp() {
        // given: five failures 31 days ago; a block lasts until a password reset, however old
        storeFailures(clientIp, uniqueEmail(), 3, daysAgo(31));
        storeFailures(clientIp, uniqueEmail(), 2, daysAgo(31));

        // when
        runTheCleanup();

        // then
        assertThat(failuresStoredFor(clientIp)).as("failures stored for the IP").isEqualTo(5);
    }

    @Test
    void shouldKeepOldFailuresThatRecentOnesAddUpToABlockWith() {
        // given: two failures 31 days ago and three yesterday: five in all, so the IP is blocked
        storeFailures(clientIp, uniqueEmail(), 2, daysAgo(31));
        storeFailures(clientIp, uniqueEmail(), 3, daysAgo(1));

        // when
        runTheCleanup();

        // then: deleting the old ones would lift the block
        assertThat(failuresStoredFor(clientIp)).as("failures stored for the IP").isEqualTo(5);
    }

    @Test
    void shouldKeepFailuresOfTheLast30Days() {
        // given
        storeFailures(clientIp, uniqueEmail(), 1, daysAgo(30));
        storeFailures(clientIp, uniqueEmail(), 2, daysAgo(29));

        // when
        runTheCleanup();

        // then
        assertThat(failuresStoredFor(clientIp)).as("failures stored for the IP").isEqualTo(3);
    }

    // --- reset links ---

    @Test
    void shouldDeleteLinksThatExpiredMoreThanADayAgo() throws Exception {
        // given: one used, one never used, both expired 25 hours ago
        String email = registerNewUser();
        storeLink(email, now.minus(Duration.ofHours(25)), true);
        storeLink(email, now.minus(Duration.ofHours(25)), false);

        // when
        runTheCleanup();

        // then
        assertThat(linksStoredFor(email)).as("links stored for the account").isZero();
    }

    @Test
    void shouldKeepLinksThatExpiredWithinTheLastDayOrAreStillValid() throws Exception {
        // given
        String email = registerNewUser();
        storeLink(email, now.minus(Duration.ofHours(23)), false);
        storeLink(email, now.plus(Duration.ofMinutes(5)), false);

        // when
        runTheCleanup();

        // then
        assertThat(linksStoredFor(email)).as("links stored for the account").isEqualTo(2);
    }

    // --- helpers ---

    /** Runs the cleanup as the scheduler does, through its @Transactional, with the clock at {@link #now}. */
    private void runTheCleanup() {
        LoginDataCleanup cleanup = new LoginDataCleanup(jdbcClient, tokenRepository, Clock.fixed(now, ZoneOffset.UTC));
        transactions.executeWithoutResult(status -> cleanup.deleteOldData());
    }

    private Instant daysAgo(int days) {
        return now.minus(Duration.ofDays(days));
    }

    private void storeFailures(String ip, String email, int failures, Instant lastFailureAt) {
        jdbcClient.sql("INSERT INTO failed_logins (ip, email_hash, failures, last_failure_at) VALUES (?, ?, ?, ?)")
                .params(ClientIps.key(ip).value(), Hashes.sha256(email), failures, Timestamp.from(lastFailureAt))
                .update();
    }

    private int failuresStoredFor(String ip) {
        return jdbcClient.sql("SELECT COALESCE(SUM(failures), 0) FROM failed_logins WHERE ip = ?")
                .param(ClientIps.key(ip).value())
                .query(Integer.class)
                .single();
    }

    /** Stores a link of the account, requested 10 minutes before it expires. */
    private void storeLink(String email, Instant expiresAt, boolean used) {
        jdbcClient.sql("""
                        INSERT INTO password_reset_tokens
                            (user_id, token_hash, requested_from_ip, created_at, expires_at, used_at)
                        SELECT id, encode(sha256(gen_random_uuid()::text::bytea), 'hex'), ?, ?, ?, ?
                        FROM users WHERE email = ?""")
                .params(ClientIps.key(clientIp).value(), Timestamp.from(expiresAt.minus(Duration.ofMinutes(10))),
                        Timestamp.from(expiresAt), used ? Timestamp.from(expiresAt.minus(Duration.ofMinutes(5))) : null,
                        email)
                .update();
    }

    private long linksStoredFor(String email) {
        return jdbcClient.sql("""
                        SELECT COUNT(*) FROM password_reset_tokens
                        WHERE user_id = (SELECT id FROM users WHERE email = ?)""")
                .param(email)
                .query(Long.class)
                .single();
    }
}
