package com.dokadako.booking.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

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

    @Test
    void shouldNotSaveRoomWhenNameIsTaken() {
        when(roomRepository.existsByNameIgnoreCaseAndActiveTrue("Blue")).thenReturn(true);

        assertThatThrownBy(() -> roomService.create(new RoomDtos.RoomRequest("Blue", 4, null)))
                .isInstanceOf(ConflictException.class);
        verify(roomRepository, never()).save(any());
    }

    @Test
    void shouldAllowKeepingSameNameOnUpdate() {
        Room room = new Room("Blue", 4, null);
        when(roomRepository.findByIdAndActiveTrue(1L)).thenReturn(Optional.of(room));
        when(roomRepository.existsByNameIgnoreCaseAndActiveTrueAndIdNot("Blue", 1L)).thenReturn(false);

        RoomDtos.RoomResponse response = roomService.update(1L, new RoomDtos.RoomRequest("Blue", 10, "Bigger"));

        assertThat(response.capacity()).isEqualTo(10);
        assertThat(response.description()).isEqualTo("Bigger");
    }

    @Test
    void shouldThrowNotFoundWhenUpdatingMissingRoom() {
        when(roomRepository.findByIdAndActiveTrue(42L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> roomService.update(42L, new RoomDtos.RoomRequest("Blue", 4, null)))
                .isInstanceOf(NotFoundException.class)
                .hasMessage("Room 42 not found");
    }

    // --- deactivate ---

    @Test
    void shouldDeactivateRoomWithoutUpcomingBookings() {
        // given: nothing upcoming as of the clock's time
        Room room = givenActiveRoom();
        when(bookingRepository.existsUpcomingInRoom(ROOM_ID, NOW)).thenReturn(false);

        // when
        roomService.deactivate(ROOM_ID);

        // then
        assertThat(room.isActive()).isFalse();
    }

    @Test
    void shouldRefuseToDeactivateRoomWithUpcomingBookingsAndKeepItActive() {
        // given
        Room room = givenActiveRoom();
        when(bookingRepository.existsUpcomingInRoom(ROOM_ID, NOW)).thenReturn(true);

        // when / then
        assertThatThrownBy(() -> roomService.deactivate(ROOM_ID))
                .isExactlyInstanceOf(ConflictException.class)
                .hasMessage("Room 1 has upcoming bookings; cancel them first");
        assertThat(room.isActive()).isTrue();
    }

    @Test
    void shouldThrowNotFoundWhenDeactivatingMissingOrInactiveRoom() {
        // given: the locking lookup sees active rooms only
        when(roomRepository.findByIdForUpdate(42L)).thenReturn(Optional.empty());

        // when / then
        assertThatThrownBy(() -> roomService.deactivate(42L))
                .isExactlyInstanceOf(NotFoundException.class)
                .hasMessage("Room 42 not found");
        verifyNoInteractions(bookingRepository);
    }

    @Test
    void shouldCheckForUpcomingBookingsOnlyAfterLockingTheRoom() {
        // given
        givenActiveRoom();
        when(bookingRepository.existsUpcomingInRoom(ROOM_ID, NOW)).thenReturn(false);

        // when
        roomService.deactivate(ROOM_ID);

        // then: a check made before taking the lock could miss a booking created in between
        InOrder inOrder = inOrder(roomRepository, bookingRepository);
        inOrder.verify(roomRepository).findByIdForUpdate(ROOM_ID);
        inOrder.verify(bookingRepository).existsUpcomingInRoom(ROOM_ID, NOW);
    }

    // --- helpers ---

    private Room givenActiveRoom() {
        Room room = new Room("Blue", 4, null);
        when(roomRepository.findByIdForUpdate(ROOM_ID)).thenReturn(Optional.of(room));
        return room;
    }
}
