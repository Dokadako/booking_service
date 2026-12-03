package com.dokadako.booking.auth;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.stereotype.Component;

/**
 * Lets each client IP queue at most {@value #MAX_PER_MINUTE} reset requests a minute, checked before the request is
 * queued. Without it, one client could fill the reset queue and delay everyone else's reset — the only way to lift
 * a login block. Kept in memory: a lost count after a restart costs nothing. The counts start afresh each minute,
 * so the map never holds more than one minute's IPs.
 */
@Component
class ResetRequestLimiter {

    static final int MAX_PER_MINUTE = 5;

    private record MinuteCounts(long minute, Map<String, Integer> perIp) {
    }

    private final AtomicReference<MinuteCounts> current = new AtomicReference<>(new MinuteCounts(-1, Map.of()));
    private final Clock clock;

    ResetRequestLimiter(Clock clock) {
        this.clock = clock;
    }

    boolean tryAcquire(String clientIp) {
        long minute = clock.millis() / 60_000;
        MinuteCounts counts = current.updateAndGet(previous -> previous.minute() == minute
                ? previous
                : new MinuteCounts(minute, new ConcurrentHashMap<>()));
        return counts.perIp().merge(ClientIps.key(clientIp), 1, Integer::sum) <= MAX_PER_MINUTE;
    }
}
