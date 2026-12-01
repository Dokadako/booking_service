package com.dokadako.booking.room;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.dokadako.booking.booking.BookingRepository;
import com.dokadako.booking.common.ConflictException;
import com.dokadako.booking.common.DatabaseErrors;
import com.dokadako.booking.common.NotFoundException;
import com.dokadako.booking.common.PageRequests;

@Service
class RoomService {

    private static final Map<String, String> SORTABLE_FIELDS = Map.of(
            "id", "id",
            "name", "name",
            "capacity", "capacity");

    private final RoomRepository roomRepository;
    private final BookingRepository bookingRepository;
    private final Clock clock;

    RoomService(RoomRepository roomRepository, BookingRepository bookingRepository, Clock clock) {
        this.roomRepository = roomRepository;
        this.bookingRepository = bookingRepository;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    Page<RoomDtos.RoomResponse> findAll(Pageable pageable) {
        return roomRepository.findAllActive(PageRequests.withAllowedSort(pageable, SORTABLE_FIELDS))
                .map(RoomDtos.RoomResponse::from);
    }

    @Transactional(readOnly = true)
    RoomDtos.RoomResponse findById(long id) {
        return RoomDtos.RoomResponse.from(getRoom(id));
    }

    @Transactional
    RoomDtos.RoomResponse create(RoomDtos.RoomRequest request) {
        if (roomRepository.existsActiveWithName(request.name())) {
            throw nameTaken(request.name());
        }
        Room room = new Room(request.name(), request.capacity(), request.description());
        saveCheckingName(room);
        return RoomDtos.RoomResponse.from(room);
    }

    @Transactional
    RoomDtos.RoomResponse update(long id, RoomDtos.RoomRequest request) {
        // Locked like deactivate: Hibernate writes every column, so an edit that read the room before a
        // concurrent deactivation committed would write active = true back.
        Room room = getActiveRoomForUpdate(id);
        if (roomRepository.existsOtherActiveWithName(request.name(), id)) {
            throw nameTaken(request.name());
        }
        room.update(request.name(), request.capacity(), request.description());
        saveCheckingName(room);
        return RoomDtos.RoomResponse.from(room);
    }

    /**
     * Rooms are deactivated, not deleted: their past bookings keep pointing at them. Bookings that have not
     * started block it, so nobody loses a booking without being told; the error lists their ids, and an admin
     * can cancel them. A meeting already in progress cannot be cancelled and simply ends in a room nobody can
     * book any more. The room is locked first, as when booking it, so no booking slips in after the check.
     */
    @Transactional
    void deactivate(long id) {
        Room room = getActiveRoomForUpdate(id);
        List<Long> upcomingBookingIds = bookingRepository.findUpcomingIdsInRoom(id, Instant.now(clock));
        if (!upcomingBookingIds.isEmpty()) {
            throw new ConflictException("Room %d has upcoming bookings; cancel them first".formatted(id),
                    Map.of("bookingIds", upcomingBookingIds));
        }
        room.deactivate();
    }

    /**
     * Flushes now, so a duplicate name that got past the check above (two admins at the same moment) is caught
     * here as a 409 and does not fail at commit as a 500.
     */
    private void saveCheckingName(Room room) {
        try {
            roomRepository.saveAndFlush(room);
        } catch (DataIntegrityViolationException ex) {
            // ux_rooms_name_lower_active (V5) is the only unique index on rooms besides the primary key.
            if (DatabaseErrors.hasSqlState(ex, DatabaseErrors.UNIQUE_VIOLATION)) {
                throw nameTaken(room.getName());
            }
            throw ex;
        }
    }

    private Room getRoom(long id) {
        return roomRepository.findActiveById(id)
                .orElseThrow(() -> new NotFoundException("Room %d not found".formatted(id)));
    }

    private Room getActiveRoomForUpdate(long id) {
        return roomRepository.findActiveByIdForUpdate(id)
                .orElseThrow(() -> new NotFoundException("Room %d not found".formatted(id)));
    }

    private static ConflictException nameTaken(String name) {
        return new ConflictException("Room with name '%s' already exists".formatted(name));
    }
}
