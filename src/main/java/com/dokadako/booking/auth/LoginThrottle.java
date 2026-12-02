package com.dokadako.booking.auth;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import com.dokadako.booking.common.TooManyRequestsException;

/**
 * Counts failed logins per client IP address. After {@value #MAX_FAILED_ATTEMPTS} failures in a row, logins from
 * that address are refused until someone completes a password reset requested from it. Accounts themselves are
 * never locked, so nobody can lock someone else out by guessing their password.
 */
@Service
class LoginThrottle {

    static final int MAX_FAILED_ATTEMPTS = 5;

    static final String BLOCKED = "Too many failed login attempts from your network. "
            + "Reset your password to log in again.";

    private final JdbcClient jdbcClient;
    private final Clock clock;

    LoginThrottle(JdbcClient jdbcClient, Clock clock) {
        this.jdbcClient = jdbcClient;
        this.clock = clock;
    }

    void checkNotBlocked(String ip) {
        int failures = jdbcClient.sql("select failures from failed_logins where ip = :ip")
                .param("ip", ip)
                .query(Integer.class)
                .optional()
                .orElse(0);
        if (failures >= MAX_FAILED_ATTEMPTS) {
            throw new TooManyRequestsException(BLOCKED);
        }
    }

    /** One statement, so failures arriving from the same address at the same moment are all counted. */
    void recordFailure(String ip) {
        jdbcClient.sql("""
                        insert into failed_logins (ip, failures, last_failure_at) values (:ip, 1, :now)
                        on conflict (ip) do update
                            set failures = failed_logins.failures + 1, last_failure_at = :now""")
                .param("ip", ip)
                .param("now", Timestamp.from(Instant.now(clock)))
                .update();
    }

    /** After a successful login or a completed password reset, the address starts again from zero. */
    void clearFailures(String ip) {
        jdbcClient.sql("delete from failed_logins where ip = :ip").param("ip", ip).update();
    }
}
