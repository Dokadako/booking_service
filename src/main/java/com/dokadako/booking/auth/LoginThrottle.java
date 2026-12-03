package com.dokadako.booking.auth;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.dokadako.booking.common.TooManyRequestsException;

/**
 * Limits failed logins per client IP. Once the failures from an IP add up to {@value #MAX_FAILED_ATTEMPTS}, every
 * login from it is refused until someone completes a password reset requested from it. Accounts themselves are
 * never locked, so nobody can lock someone else out by guessing their password.
 * <p>
 * Failures are stored per (IP, email tried) — see migration V6 — so that a successful login forgives only its own
 * account's failures. Otherwise anyone could guess four times at someone else's password, log into their own
 * account to reset the count, and repeat forever.
 */
@Service
class LoginThrottle {

    static final int MAX_FAILED_ATTEMPTS = 5;

    static final String BLOCKED_MESSAGE = "Too many failed login attempts from your network. "
            + "Reset your password to log in again.";

    private final JdbcClient jdbcClient;
    private final AdvisoryLocks locks;
    private final TransactionTemplate transactions;
    private final Clock clock;

    LoginThrottle(JdbcClient jdbcClient, AdvisoryLocks locks, TransactionTemplate transactions, Clock clock) {
        this.jdbcClient = jdbcClient;
        this.locks = locks;
        this.transactions = transactions;
        this.clock = clock;
    }

    /**
     * Counts the attempt as a failure before the password is checked, or refuses it with 429 if the IP has reached
     * the limit. Counting first matters: checking the password takes about 0.1 s, and if the failure were counted
     * only afterwards, a burst of parallel guesses would all pass the check. Attempts from one IP are counted one
     * after another, under a lock on that IP.
     */
    void reserveAttempt(ClientIpKey ip, String email) {
        // A blocked IP is refused first, with one statement outside any transaction: during a flood from it, each
        // refusal then holds a database connection only briefly, instead of queueing for the lock while holding one.
        refuseIfBlocked(ip);
        transactions.executeWithoutResult(status -> {
            locks.lock(AdvisoryLocks.Kind.LOGIN_IP, ip.value());
            // Checked again under the lock: attempts counted while this one waited may have reached the limit.
            refuseIfBlocked(ip);
            jdbcClient.sql("""
                            insert into failed_logins (ip, email_hash, failures, last_failure_at)
                            values (:ip, :emailHash, 1, :now)
                            on conflict (ip, email_hash) do update
                                set failures = failed_logins.failures + 1, last_failure_at = :now""")
                    .param("ip", ip.value())
                    .param("emailHash", Hashes.sha256(email))
                    .param("now", Timestamp.from(Instant.now(clock)))
                    .update();
        });
    }

    /** After a successful login: that account's failures from this IP are forgiven, nobody else's. */
    void forgiveFailures(ClientIpKey ip, String email) {
        jdbcClient.sql("delete from failed_logins where ip = :ip and email_hash = :emailHash")
                .param("ip", ip.value())
                .param("emailHash", Hashes.sha256(email))
                .update();
    }

    /** After a completed password reset: the IP the reset was requested from starts again from zero. */
    void unblock(ClientIpKey ip) {
        jdbcClient.sql("delete from failed_logins where ip = :ip").param("ip", ip.value()).update();
    }

    private void refuseIfBlocked(ClientIpKey ip) {
        int failures = jdbcClient.sql("select coalesce(sum(failures), 0) from failed_logins where ip = :ip")
                .param("ip", ip.value())
                .query(Integer.class)
                .single();
        if (failures >= MAX_FAILED_ATTEMPTS) {
            throw new TooManyRequestsException(BLOCKED_MESSAGE);
        }
    }
}
