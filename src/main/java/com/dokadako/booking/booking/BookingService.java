package com.dokadako.booking.booking;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.dokadako.booking.common.ConflictException;
import com.dokadako.booking.common.NotFoundException;
import com.dokadako.booking.common.PageRequests;
import com.dokadako.booking.room.Room;
import com.dokadako.booking.room.RoomRepository;
import com.dokadako.booking.user.User;
import com.dokadako.booking.user.UserRepository;

@Service
class BookingService {

    static final String ALREADY_BOOKED = "Room is already booked for this time";

    /**
     * PostgreSQL error code for a violated exclusion constraint. It means an overlapping booking only while
     * {@code ex_bookings_room_time_overlap} (migration V4) is the one exclusion constraint on {@code bookings}.
     */
    private static final String EXCLUSION_VIOLATION = "23P01";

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
        // and keeps concurrent inserts from deadlocking inside PostgreSQL.
        Room room = roomRepository.findByIdForUpdate(request.roomId())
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
            // Backstop: the database rejects an overlap that got past the check above,
            // for example from future code that forgot to lock the room.
            if (isOverlap(ex)) {
                throw new ConflictException(ALREADY_BOOKED);
            }
            throw ex;
        }
        return BookingDtos.BookingResponse.from(booking);
    }

    /**
     * Someone else's booking is reported as not found rather than forbidden, so booking ids cannot be probed.
     * Admins can cancel any booking. Concurrent changes to one booking are caught by its {@code @Version}.
     */
    @Transactional
    void cancel(long bookingId, long userId, boolean admin) {
        Optional<Booking> booking = admin
                ? bookingRepository.findById(bookingId)
                : bookingRepository.findByIdAndUserId(bookingId, userId);
        booking.orElseThrow(() -> new NotFoundException("Booking %d not found".formatted(bookingId)))
                .cancel(Instant.now(clock));
    }

    @Transactional(readOnly = true)
    Page<BookingDtos.BookingResponse> findByUser(long userId, Pageable pageable) {
        return bookingRepository.findByUserId(userId, PageRequests.withAllowedSort(pageable, SORTABLE_FIELDS))
                .map(BookingDtos.BookingResponse::from);
    }

    private static boolean isOverlap(DataIntegrityViolationException ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sqlException && EXCLUSION_VIOLATION.equals(sqlException.getSQLState())) {
                return true;
            }
        }
        return false;
    }
}
