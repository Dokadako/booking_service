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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

/** At most 5 reset requests per client IP a minute are processed; the count starts afresh every minute. */
class ResetRequestLimiterTest {

    private static final String CLIENT_IP = "203.0.113.7";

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
        assertThat(limiter.tryAcquire("203.0.113.8")).as("another IP accepted").isTrue();
    }

    @Test
    void shouldCountAllAddressesOfOneIpv6NetworkTogether() {
        // given: five from one address of a /64
        requestTimes(5, "2001:db8:a:b::1");

        // when / then
        assertThat(limiter.tryAcquire("2001:db8:a:b::2")).as("another address of that /64 accepted").isFalse();
    }

    @Test
    void shouldAcceptExactlyFiveOfTwentyRequestsArrivingAtOnce() throws Exception {
        // when: twenty threads, released at the same moment
        List<Boolean> accepted = tryAllAtOnce(20, CLIENT_IP);

        // then
        assertThat(Collections.frequency(accepted, true)).as("accepted").isEqualTo(5);
    }

    // --- helpers ---

    private List<Boolean> requestTimes(int times, String ip) {
        List<Boolean> accepted = new ArrayList<>();
        for (int i = 0; i < times; i++) {
            accepted.add(limiter.tryAcquire(ip));
        }
        return accepted;
    }

    private List<Boolean> tryAllAtOnce(int times, String ip) throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(times);
        try {
            CountDownLatch ready = new CountDownLatch(times);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Boolean>> pending = new ArrayList<>();
            for (int i = 0; i < times; i++) {
                pending.add(threads.submit(() -> {
                    ready.countDown();
                    go.await();
                    return limiter.tryAcquire(ip);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).as("all threads ready").isTrue();
            go.countDown();
            List<Boolean> accepted = new ArrayList<>();
            for (Future<Boolean> result : pending) {
                accepted.add(result.get(10, TimeUnit.SECONDS));
            }
            return accepted;
        } finally {
            threads.shutdownNow();
        }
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
