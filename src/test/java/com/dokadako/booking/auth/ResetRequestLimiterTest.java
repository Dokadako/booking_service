package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.dokadako.booking.AllAtOnce;

/**
 * At most 5 reset requests per client IP a minute are processed; the count starts afresh every minute. Which key an
 * IP has (e.g. one for a whole IPv6 /64) is ClientIps' job, see ClientIpsTest and PasswordResetServiceTest.
 */
class ResetRequestLimiterTest {

    private static final ClientIpKey CLIENT_IP = new ClientIpKey("203.0.113.7");

    /** A minute starts here, so the tests can move within it and to the next one exactly. */
    private final MutableClock clock = new MutableClock(Instant.parse("2030-06-03T10:00:00Z"));

    private final ResetRequestLimiter limiter = new ResetRequestLimiter(clock);

    @Test
    void shouldAcceptFiveRequestsFromOneIpWithinAMinute() {
        // when
        List<Boolean> accepted = requestTimes(5, CLIENT_IP);

        // then
        assertThat(accepted).as("accepted").containsOnly(true);
    }

    @Test
    void shouldRefuseTheSixthRequestFromOneIpWithinAMinute() {
        // given: five at the start of the minute
        requestTimes(5, CLIENT_IP);

        // when: the sixth at its last millisecond
        clock.advance(Duration.ofMillis(59_999));
        boolean sixth = limiter.tryAcquire(CLIENT_IP);

        // then
        assertThat(sixth).as("sixth accepted").isFalse();
    }

    @Test
    void shouldAcceptRequestsAgainInTheNextMinute() {
        // given: the minute's five used up, and a sixth refused
        requestTimes(6, CLIENT_IP);

        // when
        clock.advance(Duration.ofMinutes(1));

        // then
        assertThat(requestTimes(5, CLIENT_IP)).as("accepted in the next minute").containsOnly(true);
    }

    @Test
    void shouldCountEveryIpOnItsOwn() {
        // given
        requestTimes(5, CLIENT_IP);

        // when / then
        assertThat(limiter.tryAcquire(new ClientIpKey("203.0.113.8"))).as("another IP accepted").isTrue();
    }

    @Test
    void shouldAcceptExactlyFiveOfTwentyRequestsArrivingAtOnce() throws Exception {
        // when
        List<Boolean> accepted = AllAtOnce.run(20, () -> limiter.tryAcquire(CLIENT_IP));

        // then
        assertThat(Collections.frequency(accepted, true)).as("accepted").isEqualTo(5);
    }

    // --- helpers ---

    private List<Boolean> requestTimes(int times, ClientIpKey ip) {
        List<Boolean> accepted = new ArrayList<>();
        for (int i = 0; i < times; i++) {
            accepted.add(limiter.tryAcquire(ip));
        }
        return accepted;
    }

    /** A clock the test moves forward. */
    private static final class MutableClock extends Clock {

        private volatile Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException("not needed");
        }
    }
}
