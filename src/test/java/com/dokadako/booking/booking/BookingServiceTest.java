package com.dokadako.booking.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import com.dokadako.booking.auth.CurrentUser;
import com.dokadako.booking.common.BadRequestException;
import com.dokadako.booking.common.ConflictException;
import com.dokadako.booking.common.NotFoundException;
import com.dokadako.booking.room.Room;
import com.dokadako.booking.room.RoomRepository;
import com.dokadako.booking.user.Role;
import com.dokadako.booking.user.User;
import com.dokadako.booking.user.UserRepository;

@ExtendWith(MockitoExtension.class)
class BookingServiceTest {

    /**
     * 10:00 UTC a year from today: code that wrongly reads the system clock instead of the injected one sees
     * every time here as far ahead, and the tests fail. A fixed date would stop catching that once it passed.
     */
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.DAYS).plus(Duration.ofDays(365))
            .plus(Duration.ofHours(10));
    private static final Instant STARTS_AT = NOW.plus(Duration.ofDays(1));
    private static final Instant ENDS_AT = STARTS_AT.plus(Duration.ofHours(1));
    private static final long USER_ID = 7L;
    private static final long ADMIN_ID = 2L;
    private static final long ROOM_ID = 1L;
    private static final long BOOKING_ID = 42L;

    private static final CurrentUser USER = new CurrentUser(USER_ID, false);
    private static final CurrentUser ADMIN = new CurrentUser(ADMIN_ID, true);

    /** The message clients see, spelled out here so that changing it is a deliberate decision. */
    private static final String ALREADY_BOOKED = "Room is already booked for this time";

    @Mock
    private BookingRepository bookingRepository;

    @Mock
    private RoomRepository roomRepository;

    @Mock
    private UserRepository userRepository;

    private BookingService bookingService;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        bookingService = new BookingService(bookingRepository, roomRepository, userRepository,
                new BookingTimeRules(clock), clock);
    }

    @Test
    void shouldSaveConfirmedBookingWithCreationTimeFromClock() {
        // given
        Room room = new Room("Blue", 6, null);
        User user = new User("user@test.local", "hash", Role.USER, NOW);
        when(roomRepository.findActiveByIdForUpdate(ROOM_ID)).thenReturn(Optional.of(room));
        when(userRepository.getReferenceById(USER_ID)).thenReturn(user);
        when(bookingRepository.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));

        // when
        BookingDtos.BookingResponse response = bookingService.create(USER_ID, validRequest());

        // then
        ArgumentCaptor<Booking> saved = ArgumentCaptor.forClass(Booking.class);
        verify(bookingRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getRoom()).isSameAs(room);
        assertThat(saved.getValue().getUser()).isSameAs(user);
        assertThat(saved.getValue().getCreatedAt()).isEqualTo(NOW);
        assertThat(saved.getValue().getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(response.roomName()).isEqualTo("Blue");
        assertThat(response.startsAt()).isEqualTo(STARTS_AT);
        assertThat(response.endsAt()).isEqualTo(ENDS_AT);
    }

    @Test
    void shouldNotTouchDatabaseWhenTimeRuleIsBroken() {
        // given
        Instant pastStart = NOW.minus(Duration.ofHours(1));

        // when / then
        assertThatThrownBy(() -> bookingService.create(USER_ID,
                new BookingDtos.CreateBookingRequest(ROOM_ID, pastStart, pastStart.plus(Duration.ofHours(1)))))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(roomRepository, userRepository, bookingRepository);
    }

    @Test
    void shouldNotSaveBookingForUnknownRoom() {
        // given
        when(roomRepository.findActiveByIdForUpdate(ROOM_ID)).thenReturn(Optional.empty());

        // when / then
        assertThatThrownBy(() -> bookingService.create(USER_ID, validRequest()))
                .isInstanceOf(NotFoundException.class)
                .hasMessage("Room %d not found".formatted(ROOM_ID));
        verify(bookingRepository, never()).saveAndFlush(any());
    }

    // --- overlap check: the normal way an overlap is rejected, before anything is inserted ---

    @Test
    void shouldRejectOverlapFoundByTheCheckWithoutInserting() {
        // given
        givenRoomExists();
        when(bookingRepository.existsOverlapping(ROOM_ID, STARTS_AT, ENDS_AT)).thenReturn(true);

        // when / then
        assertThatThrownBy(() -> bookingService.create(USER_ID, validRequest()))
                .isExactlyInstanceOf(ConflictException.class)
                .hasMessage(ALREADY_BOOKED);
        verify(bookingRepository, never()).saveAndFlush(any());
        verifyNoInteractions(userRepository);
    }

    @Test
    void shouldCheckForOverlapOnlyAfterLockingTheRoom() {
        // given
        givenRoomExists();
        givenUserExists();
        givenCheckFindsNoOverlap();

        // when
        bookingService.create(USER_ID, validRequest());

        // then: a check made before taking the lock could be outdated by the time of the insert
        InOrder inOrder = inOrder(roomRepository, bookingRepository);
        inOrder.verify(roomRepository).findActiveByIdForUpdate(ROOM_ID);
        inOrder.verify(bookingRepository).existsOverlapping(ROOM_ID, STARTS_AT, ENDS_AT);
        inOrder.verify(bookingRepository).saveAndFlush(any());
    }

    // --- backstop: the check found no overlap, but the database's exclusion constraint rejects the insert,
    // --- e.g. for a booking written by a code path that forgot to lock the room

    @Test
    void shouldReportConflictWhenBackstopConstraintRejectsOverlapTheCheckMissed() {
        // given: the exclusion constraint fires (SQLState 23P01)
        givenRoomExists();
        givenUserExists();
        givenCheckFindsNoOverlap();
        when(bookingRepository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException(
                "could not execute statement", sqlException("23P01")));

        // when / then
        assertThatThrownBy(() -> bookingService.create(USER_ID, validRequest()))
                .isExactlyInstanceOf(ConflictException.class)
                .hasMessage(ALREADY_BOOKED);
    }

    @Test
    void shouldRethrowIntegrityViolationThatIsNotAnOverlapUnchanged() {
        // given: the check finds nothing, then the insert fails for another reason, a unique violation (23505);
        // which exceptions carry which SQLState is covered by DatabaseErrorsTest
        givenRoomExists();
        givenUserExists();
        givenCheckFindsNoOverlap();
        DataIntegrityViolationException uniqueViolation = new DataIntegrityViolationException(
                "could not execute statement", sqlException("23505"));
        when(bookingRepository.saveAndFlush(any())).thenThrow(uniqueViolation);

        // when / then: the very same exception instance, not a conflict and not a wrapper
        assertThatThrownBy(() -> bookingService.create(USER_ID, validRequest()))
                .isSameAs(uniqueViolation);
    }

    // --- cancel ---

    @Test
    void shouldLookOnlyAmongTheUsersOwnBookingsWhenUserCancels() {
        // given
        Booking booking = confirmedBookingStartingAt(STARTS_AT);
        when(bookingRepository.findOwnedByIdForUpdate(BOOKING_ID, USER_ID)).thenReturn(Optional.of(booking));

        // when
        bookingService.cancel(BOOKING_ID, USER);

        // then
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        verify(bookingRepository, never()).findByIdForUpdate(anyLong());
    }

    @Test
    void shouldLookAmongAllBookingsWhenAdminCancels() {
        // given: the admin is not the owner, so only a lookup by id alone finds the booking
        Booking booking = confirmedBookingStartingAt(STARTS_AT);
        when(bookingRepository.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(booking));

        // when
        bookingService.cancel(BOOKING_ID, ADMIN);

        // then
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        verify(bookingRepository, never()).findOwnedByIdForUpdate(anyLong(), anyLong());
    }

    @Test
    void shouldReportSomeoneElsesBookingAsNotFound() {
        // given: the booking exists, but not among this user's
        when(bookingRepository.findOwnedByIdForUpdate(BOOKING_ID, USER_ID)).thenReturn(Optional.empty());

        // when / then
        assertThatThrownBy(() -> bookingService.cancel(BOOKING_ID, USER))
                .isExactlyInstanceOf(NotFoundException.class)
                .hasMessage("Booking 42 not found");
    }

    @Test
    void shouldReportUnknownBookingAsNotFoundToAdmin() {
        // given
        when(bookingRepository.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.empty());

        // when / then
        assertThatThrownBy(() -> bookingService.cancel(BOOKING_ID, ADMIN))
                .isExactlyInstanceOf(NotFoundException.class)
                .hasMessage("Booking 42 not found");
    }

    @Test
    void shouldTakeTheTimeForTheStartedCheckFromTheInjectedClock() {
        // given: it started a minute before the injected clock's time, which by the real clock is a year away
        Booking booking = confirmedBookingStartingAt(NOW.minus(Duration.ofMinutes(1)));
        when(bookingRepository.findOwnedByIdForUpdate(BOOKING_ID, USER_ID)).thenReturn(Optional.of(booking));

        // when / then
        assertThatThrownBy(() -> bookingService.cancel(BOOKING_ID, USER))
                .isExactlyInstanceOf(ConflictException.class)
                .hasMessage("Booking has already started");
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
    }

    // --- helpers ---

    private static Booking confirmedBookingStartingAt(Instant startsAt) {
        return new Booking(new Room("Blue", 6, null), new User("user@test.local", "hash", Role.USER, NOW),
                startsAt, startsAt.plus(Duration.ofHours(1)), NOW.minus(Duration.ofDays(1)));
    }

    private void givenRoomExists() {
        when(roomRepository.findActiveByIdForUpdate(ROOM_ID)).thenReturn(Optional.of(new Room("Blue", 6, null)));
    }

    private void givenUserExists() {
        when(userRepository.getReferenceById(USER_ID)).thenReturn(new User("user@test.local", "hash", Role.USER, NOW));
    }

    private void givenCheckFindsNoOverlap() {
        when(bookingRepository.existsOverlapping(ROOM_ID, STARTS_AT, ENDS_AT)).thenReturn(false);
    }

    private static BookingDtos.CreateBookingRequest validRequest() {
        return new BookingDtos.CreateBookingRequest(ROOM_ID, STARTS_AT, ENDS_AT);
    }

    private static SQLException sqlException(String sqlState) {
        return new SQLException("database rejected the row", sqlState);
    }
}
