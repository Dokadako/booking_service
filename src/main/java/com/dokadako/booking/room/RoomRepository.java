package com.dokadako.booking.room;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

/** Every lookup used by the API sees active rooms only; a deactivated room behaves as not found. */
public interface RoomRepository extends JpaRepository<Room, Long> {

    Page<Room> findByActiveTrue(Pageable pageable);

    Optional<Room> findByIdAndActiveTrue(long id);

    boolean existsByNameIgnoreCaseAndActiveTrue(String name);

    boolean existsByNameIgnoreCaseAndActiveTrueAndIdNot(String name, Long id);

    /**
     * Loads an active room and locks its row until the transaction ends. On PostgreSQL, Hibernate issues
     * {@code SELECT ... FOR NO KEY UPDATE}: two such locks on one row conflict, so bookings of the same room
     * wait in line instead of deadlocking. Every code path that creates or re-confirms a booking, or changes
     * whether a room can be booked, must take it. A request that waited while the room was deactivated
     * re-checks the row when the lock is granted and finds nothing.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Room r where r.id = :id and r.active = true")
    Optional<Room> findByIdForUpdate(long id);
}
