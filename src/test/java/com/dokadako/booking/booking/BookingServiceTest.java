package com.dokadako.booking.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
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
        when(roomRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(room));
        when(userRepository.getReferenceById(7L)).thenReturn(user);
        when(bookingRepository.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));

        // when
        BookingDtos.BookingResponse response =
                bookingService.create(7L, new BookingDtos.CreateBookingRequest(1L, STARTS_AT, ENDS_AT));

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
        assertThatThrownBy(() -> bookingService.create(7L,
                new BookingDtos.CreateBookingRequest(1L, pastStart, pastStart.plus(Duration.ofHours(1)))))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(roomRepository, userRepository, bookingRepository);
    }

    @Test
    void shouldNotSaveBookingForUnknownRoom() {
        // given
        when(roomRepository.findByIdForUpdate(1L)).thenReturn(Optional.empty());

        // when / then
        assertThatThrownBy(() -> bookingService.create(7L,
                new BookingDtos.CreateBookingRequest(1L, STARTS_AT, ENDS_AT)))
                .isInstanceOf(NotFoundException.class)
                .hasMessage("Room 1 not found");
        verify(bookingRepository, never()).saveAndFlush(any());
    }

    // --- database rejects the insert ---

    @Test
    void shouldReportConflictWhenDatabaseRejectsOverlappingBooking() {
        // given: the exclusion constraint fires (SQLState 23P01)
        givenRoomAndUserExist();
        when(bookingRepository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException(
                "could not execute statement", sqlException("23P01")));

        // when / then
        assertThatThrownBy(() -> bookingService.create(7L, validRequest()))
                .isExactlyInstanceOf(ConflictException.class)
                .hasMessage(ALREADY_BOOKED);
    }

    @Test
    void shouldReportConflictWhenExclusionViolationIsNestedDeeperInCauseChain() {
        // given: the chain as Spring and Hibernate build it: Spring -> Hibernate -> JDBC
        givenRoomAndUserExist();
        ConstraintViolationException hibernate = new ConstraintViolationException(
                "could not execute statement", sqlException("23P01"), "ex_bookings_room_time_overlap");
        when(bookingRepository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException(
                "could not execute statement", hibernate));

        // when / then
        assertThatThrownBy(() -> bookingService.create(7L, validRequest()))
                .isExactlyInstanceOf(ConflictException.class)
                .hasMessage(ALREADY_BOOKED);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("integrityViolationsThatAreNotOverlaps")
    void shouldRethrowIntegrityViolationThatIsNotAnOverlapUnchanged(String description,
                                                                   DataIntegrityViolationException original) {
        // given
        givenRoomAndUserExist();
        when(bookingRepository.saveAndFlush(any())).thenThrow(original);

        // when / then: the very same exception instance, not a conflict and not a wrapper
        assertThatThrownBy(() -> bookingService.create(7L, validRequest()))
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

    // --- helpers ---

    private void givenRoomAndUserExist() {
        when(roomRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(new Room("Blue", 6, null)));
        when(userRepository.getReferenceById(7L)).thenReturn(new User("user@test.local", "hash", Role.USER, NOW));
    }

    private static BookingDtos.CreateBookingRequest validRequest() {
        return new BookingDtos.CreateBookingRequest(1L, STARTS_AT, ENDS_AT);
    }

    private static SQLException sqlException(String sqlState) {
        return new SQLException("database rejected the row", sqlState);
    }
}
