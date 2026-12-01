package com.dokadako.booking.booking;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.dokadako.booking.auth.CurrentUser;
import com.dokadako.booking.common.ConflictException;
import com.dokadako.booking.common.DatabaseErrors;
import com.dokadako.booking.common.NotFoundException;
import com.dokadako.booking.common.PageRequests;
import com.dokadako.booking.room.Room;
import com.dokadako.booking.room.RoomRepository;
import com.dokadako.booking.user.User;
import com.dokadako.booking.user.UserRepository;

@Service
class BookingService {

    static final String ALREADY_BOOKED = "Room is already booked for this time";

    private static final Map<String, String> SORTABLE_FIELDS = Map.of(
            "startsAt", "startsAt",
            "endsAt", "endsAt",
            "createdAt", "createdAt",
            "status", "status",
            "roomName", "room.name");

    private final BookingRepository bookingRepository;
    private final RoomRepository roomRepository;
    private final UserRepository userRepository;
    private final BookingTimeRules timeRules;
    private final Clock clock;

    BookingService(BookingRepository bookingRepository, RoomRepository roomRepository,
                   UserRepository userRepository, BookingTimeRules timeRules, Clock clock) {
        this.bookingRepository = bookingRepository;
        this.roomRepository = roomRepository;
        this.userRepository = userRepository;
        this.timeRules = timeRules;
        this.clock = clock;
    }

    @Transactional
    BookingDtos.BookingResponse create(long userId, BookingDtos.CreateBookingRequest request) {
        timeRules.check(request.startsAt(), request.endsAt());
        // Bookings of one room are created one at a time: the lock makes the overlap check below reliable
        // and keeps concurrent inserts from deadlocking inside PostgreSQL. A deactivated room is not found.
        Room room = roomRepository.findActiveByIdForUpdate(request.roomId())
                .orElseThrow(() -> new NotFoundException("Room %d not found".formatted(request.roomId())));
        if (bookingRepository.existsOverlapping(request.roomId(), request.startsAt(), request.endsAt())) {
            throw new ConflictException(ALREADY_BOOKED);
        }
        // The id comes from a verified token, so a reference is enough: no extra SELECT for the user.
        User user = userRepository.getReferenceById(userId);
        Booking booking = new Booking(room, user, request.startsAt(), request.endsAt(), Instant.now(clock));
        try {
            // saveAndFlush runs the INSERT inside this try whatever the id strategy, so a violation is
            // caught here instead of failing at commit as a 500.
            bookingRepository.saveAndFlush(booking);
        } catch (DataIntegrityViolationException ex) {
            // Backstop for an overlap that got past the check, e.g. from future code that skips the room lock.
            // 23P01 means an overlap while ex_bookings_room_time_overlap (V4) is the one exclusion constraint.
            if (DatabaseErrors.hasSqlState(ex, DatabaseErrors.EXCLUSION_VIOLATION)) {
                throw new ConflictException(ALREADY_BOOKED);
            }
            throw ex;
        }
        return BookingDtos.BookingResponse.from(booking);
    }

    /**
     * Locks the booking, so two cancels of it run one after another and both answer 204.
     * A booking that has already started cannot be cancelled (see {@link Booking#cancel}).
     */
    @Transactional
    void cancel(long bookingId, CurrentUser user) {
        Booking booking = findVisibleTo(bookingId, user)
                .orElseThrow(() -> new NotFoundException("Booking %d not found".formatted(bookingId)));
        booking.cancel(Instant.now(clock));
    }

    @Transactional(readOnly = true)
    Page<BookingDtos.BookingResponse> findByUser(long userId, Pageable pageable) {
        return bookingRepository.findByUserId(userId, PageRequests.withAllowedSort(pageable, SORTABLE_FIELDS))
                .map(BookingDtos.BookingResponse::from);
    }

    /**
     * Admins see every booking; anyone else only their own, so someone else's booking reads as not found
     * rather than forbidden, and booking ids cannot be probed.
     */
    private Optional<Booking> findVisibleTo(long bookingId, CurrentUser user) {
        return user.admin()
                ? bookingRepository.findByIdForUpdate(bookingId)
                : bookingRepository.findOwnedByIdForUpdate(bookingId, user.id());
    }
}
