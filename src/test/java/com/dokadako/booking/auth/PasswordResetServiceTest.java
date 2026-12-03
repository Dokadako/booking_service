package com.dokadako.booking.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Taking a reset request: the client IP becomes its key, the per-minute limit is checked, and only then is the request
 * handed to the background worker. With the real ResetRequestLimiter and a fixed clock; confirming a link is tested
 * against PostgreSQL in PasswordResetConfirmIntegrationTest and PasswordResetRaceIntegrationTest.
 */
@ExtendWith(MockitoExtension.class)
class PasswordResetServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2030-06-03T10:00:00Z"), ZoneOffset.UTC);
    private static final String EMAIL = "user@test.local";

    @Mock
    private PasswordResetWorker worker;

    @Mock
    private PasswordResetTokenRepository tokenRepository;

    @Mock
    private AdvisoryLocks locks;

    @Mock
    private LoginThrottle loginThrottle;

    @Mock
    private PasswordEncoder passwordEncoder;

    private PasswordResetService service;

    @BeforeEach
    void setUp() {
        service = new PasswordResetService(new ResetRequestLimiter(CLOCK), worker, tokenRepository, locks,
                loginThrottle, passwordEncoder, CLOCK);
    }

    @Test
    void shouldHandTheRequestToTheWorkerWithTheKeyOfTheClientIp() {
        // when
        service.requestReset(EMAIL, "203.0.113.010");

        // then: the worker counts and stores by the key, never by the raw IP
        verify(worker).process(EMAIL, new ClientIpKey("203.0.113.10"));
    }

    @Test
    void shouldNotHandOnTheSixthRequestFromAnIpWithinAMinute() {
        // when
        for (int i = 0; i < 6; i++) {
            service.requestReset(EMAIL, "203.0.113.7");
        }

        // then
        verify(worker, times(5)).process(anyString(), any());
    }

    @Test
    void shouldCountAllAddressesOfAnIpv6NetworkTowardsOneLimit() {
        // given: five requests from one address of a /64
        for (int i = 0; i < 5; i++) {
            service.requestReset(EMAIL, "2001:db8:a:b::1");
        }

        // when: another address of the same /64, which one client usually has entirely
        service.requestReset("other@test.local", "2001:db8:a:b::2");

        // then
        verify(worker, never()).process(eq("other@test.local"), any());
    }
}
