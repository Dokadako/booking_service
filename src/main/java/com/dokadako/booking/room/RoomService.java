package com.dokadako.booking.room;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.dokadako.booking.booking.BookingRepository;
import com.dokadako.booking.common.ConflictException;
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
        return roomRepository.findByActiveTrue(PageRequests.withAllowedSort(pageable, SORTABLE_FIELDS))
                .map(RoomDtos.RoomResponse::from);
    }

    @Transactional(readOnly = true)
    RoomDtos.RoomResponse findById(long id) {
        return RoomDtos.RoomResponse.from(getRoom(id));
    }

    @Transactional
    RoomDtos.RoomResponse create(RoomDtos.RoomRequest request) {
        if (roomRepository.existsByNameIgnoreCaseAndActiveTrue(request.name())) {
            throw new ConflictException("Room with name '%s' already exists".formatted(request.name()));
        }
        Room room = roomRepository.save(new Room(request.name(), request.capacity(), request.description()));
        return RoomDtos.RoomResponse.from(room);
    }

    @Transactional
    RoomDtos.RoomResponse update(long id, RoomDtos.RoomRequest request) {
        // Locked like deactivate: Hibernate writes every column, so an edit that read the room before a
        // concurrent deactivation committed would write active = true back.
        Room room = roomRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new NotFoundException("Room %d not found".formatted(id)));
        if (roomRepository.existsByNameIgnoreCaseAndActiveTrueAndIdNot(request.name(), id)) {
            throw new ConflictException("Room with name '%s' already exists".formatted(request.name()));
        }
        room.update(request.name(), request.capacity(), request.description());
        return RoomDtos.RoomResponse.from(room);
    }

    /**
     * Rooms are deactivated, not deleted: their past bookings keep pointing at them. A room with upcoming
     * bookings cannot be deactivated, so nobody loses a booking without being told. The room is locked first,
     * as when booking it, so no booking can slip in between the check and the change.
     */
    @Transactional
    void deactivate(long id) {
        Room room = roomRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new NotFoundException("Room %d not found".formatted(id)));
        if (bookingRepository.existsUpcomingInRoom(id, Instant.now(clock))) {
            throw new ConflictException("Room %d has upcoming bookings; cancel them first".formatted(id));
        }
        room.deactivate();
    }

    private Room getRoom(long id) {
        return roomRepository.findByIdAndActiveTrue(id)
                .orElseThrow(() -> new NotFoundException("Room %d not found".formatted(id)));
    }
}
