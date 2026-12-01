package com.dokadako.booking.booking;

import java.time.Instant;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface BookingRepository extends JpaRepository<Booking, Long> {

    /** Loads the room in the same query, because the response includes the room name. */
    @EntityGraph(attributePaths = "room")
    Page<Booking> findByUserId(Long userId, Pageable pageable);

    /**
     * Two time ranges overlap when each one starts before the other ends; {@code &&} is PostgreSQL's
     * "overlaps" for ranges, and {@code '[)'} lets 10:00-11:00 and 11:00-12:00 touch without overlapping.
     * Why native SQL: written with the same expression as the exclusion constraint (V4), the check is answered
     * from that constraint's index. The equivalent {@code starts_at < :endsAt and ends_at > :startsAt} reads
     * every earlier booking of the room, which grows with its history and runs while the room is locked.
     */
    @Query(nativeQuery = true, value = """
            select exists (
                select 1 from bookings
                where room_id = :roomId
                  and status = 'CONFIRMED'
                  and tstzrange(starts_at, ends_at, '[)') && tstzrange(:startsAt, :endsAt, '[)'))""")
    boolean existsOverlapping(long roomId, Instant startsAt, Instant endsAt);

    /** Confirmed bookings of the room that have not ended yet, including one in progress. */
    @Query("""
            select count(b) > 0 from Booking b
            where b.room.id = :roomId
              and b.status = com.dokadako.booking.booking.BookingStatus.CONFIRMED
              and b.endsAt > :now""")
    boolean existsUpcomingInRoom(long roomId, Instant now);

    Optional<Booking> findByIdAndUserId(long id, long userId);
}
