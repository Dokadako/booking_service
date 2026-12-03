package com.dokadako.booking.auth;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * PostgreSQL advisory locks: a lock on a value, such as an IP or an account, rather than on a row. They are held
 * until the surrounding transaction ends, so they must be taken inside one.
 */
@Component
class AdvisoryLocks {

    /**
     * What is locked. The number is the first of the two keys {@code pg_advisory_xact_lock} takes, so locks on the
     * same value for different purposes never meet. Advisory locks are database-wide: other code that uses them
     * must not reuse these numbers.
     */
    enum Kind {
        LOGIN_IP(1),
        RESET_IP(2),
        RESET_ACCOUNT(3);

        private final int number;

        Kind(int number) {
            this.number = number;
        }
    }

    private final JdbcClient jdbcClient;

    AdvisoryLocks(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * Waits until no other transaction holds this lock. The second key must be an int, so the value is hashed with
     * {@code hashtext}; two values with the same hash only make two unrelated requests wait for each other.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void lock(Kind kind, String value) {
        jdbcClient.sql("select pg_advisory_xact_lock(:kind, hashtext(:value))")
                .param("kind", kind.number)
                .param("value", value)
                .query()
                .singleRow();
    }
}
