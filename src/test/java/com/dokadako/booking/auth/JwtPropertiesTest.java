package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;

class JwtPropertiesTest {

    /** SecurityConfig checks the key when it builds it; the properties do not. */
    private static final String ANY_SECRET = "not-checked-here";

    @ParameterizedTest(name = "ttl {0}")
    @NullSource
    @MethodSource("ttlsThatAreNotPositiveOrLongerThanADay")
    void shouldRejectTtlThatIsMissingNotPositiveOrLongerThan24Hours(Duration ttl) {
        assertThatThrownBy(() -> new JwtProperties(ANY_SECRET, ttl))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("JWT_TTL must be positive and at most 24 hours");
    }

    static Stream<Duration> ttlsThatAreNotPositiveOrLongerThanADay() {
        return Stream.of(
                Duration.ZERO,
                Duration.ofSeconds(-1),
                Duration.ofHours(24).plusSeconds(1));
    }

    @Test
    void shouldAcceptTtlOfExactly24Hours() {
        // when
        JwtProperties properties = new JwtProperties(ANY_SECRET, Duration.ofHours(24));

        // then
        assertThat(properties.ttl()).isEqualTo(Duration.ofHours(24));
    }
}
