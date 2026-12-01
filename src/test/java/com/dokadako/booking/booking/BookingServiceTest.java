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
import java.util.Optional;
import java.util.stream.Stream;

import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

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

    private static final Instant NOW = Instant.parse("2030-06-03T10:00:00Z");
    private static final Instant STARTS_AT = NOW.plus(Duration.ofDays(1));
    private static final Instant ENDS_AT = STARTS_AT.plus(Duration.ofHours(1));
    private static final long USER_ID = 7L;
    private static final long ROOM_ID = 1L;
    private static final long BOOKING_ID = 42L;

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
        when(roomRepository.findByIdForUpdate(ROOM_ID)).thenReturn(Optional.of(room));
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
        when(roomRepository.findByIdForUpdate(ROOM_ID)).thenReturn(Optional.empty());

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
        inOrder.verify(roomRepository).findByIdForUpdate(ROOM_ID);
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
    void shouldReportConflictWhenBackstopViolationIsNestedDeeperInCauseChain() {
        // given: the chain as Spring and Hibernate build it: Spring -> Hibernate -> JDBC
        givenRoomExists();
        givenUserExists();
        givenCheckFindsNoOverlap();
        ConstraintViolationException hibernate = new ConstraintViolationException(
                "could not execute statement", sqlException("23P01"), "ex_bookings_room_time_overlap");
        when(bookingRepository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException(
                "could not execute statement", hibernate));

        // when / then
        assertThatThrownBy(() -> bookingService.create(USER_ID, validRequest()))
                .isExactlyInstanceOf(ConflictException.class)
                .hasMessage(ALREADY_BOOKED);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("integrityViolationsThatAreNotOverlaps")
    void shouldRethrowIntegrityViolationThatIsNotAnOverlapUnchanged(String description,
                                                                   DataIntegrityViolationException original) {
        // given: the check finds nothing, then the insert fails for a reason other than an overlap
        givenRoomExists();
        givenUserExists();
        givenCheckFindsNoOverlap();
        when(bookingRepository.saveAndFlush(any())).thenThrow(original);

        // when / then: the very same exception instance, not a conflict and not a wrapper
        assertThatThrownBy(() -> bookingService.create(USER_ID, validRequest()))
                .isSameAs(original);
    }

    static Stream<Arguments> integrityViolationsThatAreNotOverlaps() {
        return Stream.of(
                Arguments.of("unique violation 23505",
                        new DataIntegrityViolationException("could not execute statement", sqlException("23505"))),
                Arguments.of("unique violation 23505 behind Hibernate's exception",
                        new DataIntegrityViolationException("could not execute statement",
                                new ConstraintViolationException("could not execute statement",
                                        sqlException("23505"), "some_unique_key"))),
                Arguments.of("SQLException without SQLState",
                        new DataIntegrityViolationException("could not execute statement",
                                new SQLException("no state"))),
                Arguments.of("no cause at all",
                        new DataIntegrityViolationException("not-null property references a null value")),
                Arguments.of("cause chain without SQLException",
                        new DataIntegrityViolationException("could not execute statement",
                                new IllegalStateException("not a JDBC error"))));
    }

    // --- cancel ---

    @Test
    void shouldLookOnlyAmongTheUsersOwnBookingsWhenUserCancels() {
        // given
        Booking booking = confirmedBookingStartingAt(STARTS_AT);
        when(bookingRepository.findByIdAndUserId(BOOKING_ID, USER_ID)).thenReturn(Optional.of(booking));

        // when
        bookingService.cancel(BOOKING_ID, USER_ID, false);

        // then
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        verify(bookingRepository, never()).findById(any());
    }

    @Test
    void shouldLookAmongAllBookingsWhenAdminCancels() {
        // given: the admin's own id is not the owner's, so only a lookup by id alone finds it
        Booking booking = confirmedBookingStartingAt(STARTS_AT);
        when(bookingRepository.findById(BOOKING_ID)).thenReturn(Optional.of(booking));

        // when
        bookingService.cancel(BOOKING_ID, USER_ID, true);

        // then
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        verify(bookingRepository, never()).findByIdAndUserId(anyLong(), anyLong());
    }

    @Test
    void shouldReportSomeoneElsesBookingAsNotFound() {
        // given: the booking exists, but not among this user's
        when(bookingRepository.findByIdAndUserId(BOOKING_ID, USER_ID)).thenReturn(Optional.empty());

        // when / then
        assertThatThrownBy(() -> bookingService.cancel(BOOKING_ID, USER_ID, false))
                .isExactlyInstanceOf(NotFoundException.class)
                .hasMessage("Booking 42 not found");
    }

    @Test
    void shouldReportUnknownBookingAsNotFoundToAdmin() {
        // given
        when(bookingRepository.findById(BOOKING_ID)).thenReturn(Optional.empty());

        // when / then
        assertThatThrownBy(() -> bookingService.cancel(BOOKING_ID, USER_ID, true))
                .isExactlyInstanceOf(NotFoundException.class)
                .hasMessage("Booking 42 not found");
    }

    @Test
    void shouldTakeTheTimeForTheStartedCheckFromTheInjectedClock() {
        // given: started a minute before the fixed clock's time; by the real clock, years earlier, it lies ahead
        Booking booking = confirmedBookingStartingAt(NOW.minus(Duration.ofMinutes(1)));
        when(bookingRepository.findByIdAndUserId(BOOKING_ID, USER_ID)).thenReturn(Optional.of(booking));

        // when / then
        assertThatThrownBy(() -> bookingService.cancel(BOOKING_ID, USER_ID, false))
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
        when(roomRepository.findByIdForUpdate(ROOM_ID)).thenReturn(Optional.of(new Room("Blue", 6, null)));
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
