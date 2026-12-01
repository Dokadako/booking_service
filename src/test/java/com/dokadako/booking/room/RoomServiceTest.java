package com.dokadako.booking.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import com.dokadako.booking.booking.BookingRepository;
import com.dokadako.booking.common.ConflictException;
import com.dokadako.booking.common.NotFoundException;

@ExtendWith(MockitoExtension.class)
class RoomServiceTest {

    private static final Instant NOW = Instant.parse("2030-06-03T10:00:00Z");
    private static final long ROOM_ID = 1L;

    @Mock
    private RoomRepository roomRepository;

    @Mock
    private BookingRepository bookingRepository;

    private RoomService roomService;

    @BeforeEach
    void setUp() {
        roomService = new RoomService(roomRepository, bookingRepository, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // --- create ---

    @Test
    void shouldNotSaveRoomWhenNameIsTaken() {
        // given
        when(roomRepository.existsActiveWithName("Blue")).thenReturn(true);

        // when / then
        assertThatThrownBy(() -> roomService.create(roomNamed("Blue")))
                .isExactlyInstanceOf(ConflictException.class)
                .hasMessage("Room with name 'Blue' already exists");
        verify(roomRepository, never()).saveAndFlush(any());
    }

    @Test
    void shouldReportNameTakenWhenTheUniqueIndexRejectsTheInsert() {
        // given: another admin took the name between the check and the insert
        when(roomRepository.existsActiveWithName("Blue")).thenReturn(false);
        when(roomRepository.saveAndFlush(any())).thenThrow(integrityViolation("23505"));

        // when / then
        assertThatThrownBy(() -> roomService.create(roomNamed("Blue")))
                .isExactlyInstanceOf(ConflictException.class)
                .hasMessage("Room with name 'Blue' already exists");
    }

    @Test
    void shouldRethrowIntegrityViolationThatIsNotADuplicateNameUnchanged() {
        // given: a check constraint (23514) rather than the unique index
        DataIntegrityViolationException checkViolation = integrityViolation("23514");
        when(roomRepository.existsActiveWithName("Blue")).thenReturn(false);
        when(roomRepository.saveAndFlush(any())).thenThrow(checkViolation);

        // when / then
        assertThatThrownBy(() -> roomService.create(roomNamed("Blue")))
                .isSameAs(checkViolation);
    }

    // --- update ---

    @Test
    void shouldAllowKeepingSameNameOnUpdate() {
        // given
        Room room = givenActiveRoom();
        when(roomRepository.existsOtherActiveWithName("Blue", ROOM_ID)).thenReturn(false);

        // when
        RoomDtos.RoomResponse response = roomService.update(ROOM_ID, new RoomDtos.RoomRequest("Blue", 10, "Bigger"));

        // then
        assertThat(response.capacity()).isEqualTo(10);
        assertThat(response.description()).isEqualTo("Bigger");
        verify(roomRepository).saveAndFlush(room);
    }

    @Test
    void shouldReportNameTakenWhenTheUniqueIndexRejectsTheRename() {
        // given: another admin took the name between the check and the update
        givenActiveRoom();
        when(roomRepository.existsOtherActiveWithName("Green", ROOM_ID)).thenReturn(false);
        when(roomRepository.saveAndFlush(any())).thenThrow(integrityViolation("23505"));

        // when / then
        assertThatThrownBy(() -> roomService.update(ROOM_ID, roomNamed("Green")))
                .isExactlyInstanceOf(ConflictException.class)
                .hasMessage("Room with name 'Green' already exists");
    }

    @Test
    void shouldThrowNotFoundWhenUpdatingMissingOrInactiveRoom() {
        // given: the locking lookup sees active rooms only
        when(roomRepository.findActiveByIdForUpdate(42L)).thenReturn(Optional.empty());

        // when / then
        assertThatThrownBy(() -> roomService.update(42L, roomNamed("Blue")))
                .isExactlyInstanceOf(NotFoundException.class)
                .hasMessage("Room 42 not found");
    }

    // --- deactivate ---

    @Test
    void shouldDeactivateRoomWithoutUpcomingBookings() {
        // given: nothing ahead as of the clock's time
        Room room = givenActiveRoom();
        when(bookingRepository.findUpcomingIdsInRoom(ROOM_ID, NOW)).thenReturn(List.of());

        // when
        roomService.deactivate(ROOM_ID);

        // then
        assertThat(room.isActive()).isFalse();
    }

    @Test
    void shouldRefuseToDeactivateRoomWithUpcomingBookingsListThemAndKeepItActive() {
        // given
        Room room = givenActiveRoom();
        when(bookingRepository.findUpcomingIdsInRoom(ROOM_ID, NOW)).thenReturn(List.of(12L, 11L));

        // when
        ConflictException refusal = catchThrowableOfType(ConflictException.class,
                () -> roomService.deactivate(ROOM_ID));

        // then: the ids in the order the repository gives them, soonest first
        assertThat(refusal).hasMessage("Room 1 has upcoming bookings; cancel them first");
        assertThat(refusal.getProperties()).isEqualTo(Map.of("bookingIds", List.of(12L, 11L)));
        assertThat(room.isActive()).isTrue();
    }

    @Test
    void shouldThrowNotFoundWhenDeactivatingMissingOrInactiveRoom() {
        // given: the locking lookup sees active rooms only
        when(roomRepository.findActiveByIdForUpdate(42L)).thenReturn(Optional.empty());

        // when / then
        assertThatThrownBy(() -> roomService.deactivate(42L))
                .isExactlyInstanceOf(NotFoundException.class)
                .hasMessage("Room 42 not found");
        verifyNoInteractions(bookingRepository);
    }

    @Test
    void shouldLookForUpcomingBookingsOnlyAfterLockingTheRoom() {
        // given
        givenActiveRoom();
        when(bookingRepository.findUpcomingIdsInRoom(ROOM_ID, NOW)).thenReturn(List.of());

        // when
        roomService.deactivate(ROOM_ID);

        // then: a check made before taking the lock could miss a booking created in between
        InOrder inOrder = inOrder(roomRepository, bookingRepository);
        inOrder.verify(roomRepository).findActiveByIdForUpdate(ROOM_ID);
        inOrder.verify(bookingRepository).findUpcomingIdsInRoom(ROOM_ID, NOW);
    }

    // --- helpers ---

    private Room givenActiveRoom() {
        Room room = new Room("Blue", 4, null);
        when(roomRepository.findActiveByIdForUpdate(ROOM_ID)).thenReturn(Optional.of(room));
        return room;
    }

    private static RoomDtos.RoomRequest roomNamed(String name) {
        return new RoomDtos.RoomRequest(name, 4, null);
    }

    /** What Spring throws when PostgreSQL rejects a row with this SQLState. */
    private static DataIntegrityViolationException integrityViolation(String sqlState) {
        return new DataIntegrityViolationException("could not execute statement",
                new SQLException("database rejected the row", sqlState));
    }
}
