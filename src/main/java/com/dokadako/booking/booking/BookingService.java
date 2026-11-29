package com.dokadako.booking.booking;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;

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

    /** PostgreSQL error code for a violated exclusion constraint, here: an overlapping booking. */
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
        // Locking the room makes concurrent bookings of it run one after another. Without the lock,
        // inserts racing for the same slot can deadlock inside PostgreSQL and fail with a 500.
        Room room = roomRepository.findByIdForUpdate(request.roomId())
                .orElseThrow(() -> new NotFoundException("Room %d not found".formatted(request.roomId())));
        // The id comes from a verified token, so a reference is enough: no extra SELECT for the user.
        User user = userRepository.getReferenceById(userId);
        Booking booking = new Booking(room, user, request.startsAt(), request.endsAt(), Instant.now(clock));
        try {
            // Flush now, so an overlap rejected by the database surfaces here and not at commit.
            bookingRepository.saveAndFlush(booking);
        } catch (DataIntegrityViolationException ex) {
            if (isOverlap(ex)) {
                throw new ConflictException("Room is already booked for this time");
            }
            throw ex;
        }
        return BookingDtos.BookingResponse.from(booking);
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
