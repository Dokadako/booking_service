package com.dokadako.booking.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.dokadako.booking.common.ConflictException;
import com.dokadako.booking.room.Room;
import com.dokadako.booking.user.Role;
import com.dokadako.booking.user.User;

class BookingTest {

    private static final Instant NOW = Instant.parse("2030-06-03T10:00:00Z");

    // --- cancel ---

    @Test
    void shouldCancelBookingThatStartsLater() {
        // given: it starts one second from now
        Booking booking = confirmedBookingStartingAt(NOW.plusSeconds(1));

        // when
        booking.cancel(NOW);

        // then
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CANCELLED);
    }

    @Test
    void shouldRefuseToCancelBookingThatStartsRightNow() {
        // given
        Booking booking = confirmedBookingStartingAt(NOW);

        // when / then
        assertThatThrownBy(() -> booking.cancel(NOW))
                .isExactlyInstanceOf(ConflictException.class)
                .hasMessage("Booking has already started");
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
    }

    @Test
    void shouldRefuseToCancelBookingThatHasStarted() {
        // given: it started one second ago
        Booking booking = confirmedBookingStartingAt(NOW.minusSeconds(1));

        // when / then
        assertThatThrownBy(() -> booking.cancel(NOW))
                .isExactlyInstanceOf(ConflictException.class)
                .hasMessage("Booking has already started");
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
    }

    @Test
    void shouldIgnoreSecondCancelEvenAfterTheBookingWouldHaveStarted() {
        // given: cancelled an hour before it was due to start
        Booking booking = confirmedBookingStartingAt(NOW);
        booking.cancel(NOW.minus(Duration.ofHours(1)));

        // when / then: cancelling again after the start time is a no-op, not a conflict
        assertThatCode(() -> booking.cancel(NOW.plus(Duration.ofHours(1))))
                .doesNotThrowAnyException();
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CANCELLED);
    }

    // --- helpers ---

    private static Booking confirmedBookingStartingAt(Instant startsAt) {
        Room room = new Room("Blue", 6, null);
        User user = new User("user@test.local", "hash", Role.USER, NOW.minus(Duration.ofDays(30)));
        return new Booking(room, user, startsAt, startsAt.plus(Duration.ofHours(1)), NOW.minus(Duration.ofDays(1)));
    }
}
