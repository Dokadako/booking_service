package com.dokadako.booking.auth;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import org.springframework.stereotype.Component;

/**
 * Lets each client IP queue at most {@value #MAX_PER_MINUTE} reset requests a minute, checked before the request is
 * queued. Without it, one client could fill the reset queue and delay everyone else's reset — the only way to lift
 * a login block. Kept in memory: a lost count after a restart costs nothing. The counts start afresh every minute,
 * so the map never holds more than one minute's IPs.
 */
@Component
class ResetRequestLimiter {

    static final int MAX_PER_MINUTE = 5;

    private static final Duration WINDOW = Duration.ofMinutes(1);

    private final Clock clock;
    private final Map<ClientIpKey, Integer> countsThisMinute = new HashMap<>();
    private long currentMinute = -1;

    ResetRequestLimiter(Clock clock) {
        this.clock = clock;
    }

    /** Synchronized: plain and fast enough for a form people submit a few times. */
    synchronized boolean tryAcquire(ClientIpKey ip) {
        long minute = clock.millis() / WINDOW.toMillis();
        if (minute != currentMinute) {
            countsThisMinute.clear();
            currentMinute = minute;
        }
        return countsThisMinute.merge(ip, 1, Integer::sum) <= MAX_PER_MINUTE;
    }
}
