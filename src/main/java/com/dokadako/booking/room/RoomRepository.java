package com.dokadako.booking.room;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

/**
 * The API works with active rooms only, through the lookups named {@code ...Active...}: a deactivated room
 * behaves as not found. The inherited {@code findById} and {@code findAll} also return deactivated rooms.
 */
public interface RoomRepository extends JpaRepository<Room, Long> {

    @Query("select r from Room r where r.active = true")
    Page<Room> findAllActive(Pageable pageable);

    @Query("select r from Room r where r.id = :id and r.active = true")
    Optional<Room> findActiveById(long id);

    @Query("select count(r) > 0 from Room r where lower(r.name) = lower(:name) and r.active = true")
    boolean existsActiveWithName(String name);

    @Query("select count(r) > 0 from Room r where lower(r.name) = lower(:name) and r.active = true and r.id <> :id")
    boolean existsOtherActiveWithName(String name, long id);

    /**
     * Loads an active room and locks its row until the transaction ends. On PostgreSQL, Hibernate issues
     * {@code SELECT ... FOR NO KEY UPDATE}: two such locks on one row conflict, so requests for the same room
     * run one after another. A request that waited while the room was deactivated re-checks the row when
     * the lock is granted and finds nothing. README, "Design decision", lists which code paths must take it.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Room r where r.id = :id and r.active = true")
    Optional<Room> findActiveByIdForUpdate(long id);
}
