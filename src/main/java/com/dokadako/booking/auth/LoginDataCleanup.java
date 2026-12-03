package com.dokadako.booking.auth;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Deletes login data nobody needs any more, once a day, so the tables do not grow forever. */
@Component
class LoginDataCleanup {

    /** Failures this old no longer count, unless their IP is blocked: a block stays until a password reset. */
    static final Duration FORGET_FAILURES_AFTER = Duration.ofDays(30);

    /** Expired reset links are kept a day longer, so a support question about one can still be answered. */
    static final Duration KEEP_EXPIRED_LINKS = Duration.ofDays(1);

    private static final Logger log = LoggerFactory.getLogger(LoginDataCleanup.class);

    private final JdbcClient jdbcClient;
    private final PasswordResetTokenRepository tokenRepository;
    private final Clock clock;

    LoginDataCleanup(JdbcClient jdbcClient, PasswordResetTokenRepository tokenRepository, Clock clock) {
        this.jdbcClient = jdbcClient;
        this.tokenRepository = tokenRepository;
        this.clock = clock;
    }

    @Scheduled(cron = "0 17 3 * * *", zone = "UTC")
    @Transactional
    public void deleteOldData() {
        Instant now = Instant.now(clock);
        int failures = jdbcClient.sql("""
                        delete from failed_logins old
                        where old.last_failure_at < :cutoff
                          and (select sum(f.failures) from failed_logins f where f.ip = old.ip) < :limit""")
                .param("cutoff", Timestamp.from(now.minus(FORGET_FAILURES_AFTER)))
                .param("limit", LoginThrottle.MAX_FAILED_ATTEMPTS)
                .update();
        int links = tokenRepository.deleteExpiredBefore(now.minus(KEEP_EXPIRED_LINKS));
        log.info("Deleted {} old failed-login records and {} expired reset links", failures, links);
    }
}
