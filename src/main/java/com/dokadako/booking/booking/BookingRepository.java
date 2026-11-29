package com.dokadako.booking.booking;

import java.time.Instant;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface BookingRepository extends JpaRepository<Booking, Long> {

    /** Loads the room in the same query, because the response includes the room name. */
    @EntityGraph(attributePaths = "room")
    Page<Booking> findByUserId(Long userId, Pageable pageable);

    /** Two time ranges overlap when each one starts before the other ends. */
    @Query("""
            select count(b) > 0 from Booking b
            where b.room.id = :roomId
              and b.status = com.dokadako.booking.booking.BookingStatus.CONFIRMED
              and b.startsAt < :endsAt
              and b.endsAt > :startsAt""")
    boolean existsOverlapping(long roomId, Instant startsAt, Instant endsAt);
}
