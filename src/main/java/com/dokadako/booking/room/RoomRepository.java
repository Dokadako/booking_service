package com.dokadako.booking.room;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface RoomRepository extends JpaRepository<Room, Long> {

    boolean existsByNameIgnoreCase(String name);

    boolean existsByNameIgnoreCaseAndIdNot(String name, Long id);

    /**
     * Loads the room and locks its row until the transaction ends. On PostgreSQL, Hibernate issues
     * {@code SELECT ... FOR NO KEY UPDATE}: two such locks on one row conflict, so bookings of the same room
     * wait in line instead of deadlocking. Every code path that creates or re-confirms a booking must take it.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Room r where r.id = :id")
    Optional<Room> findByIdForUpdate(long id);
}
