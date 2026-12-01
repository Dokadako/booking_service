package com.dokadako.booking.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.dokadako.booking.AbstractIntegrationTest;
import com.dokadako.booking.booking.BookingStatus;
import com.jayway.jsonpath.JsonPath;

class RoomDeactivationIntegrationTest extends AbstractIntegrationTest {

    private static final String HAS_UPCOMING_BOOKINGS = "Room %d has upcoming bookings; cancel them first";
    private static final String NOT_FOUND = "Room %d not found";

    /** lock_timeout is 2 s in application-test.yml: each request must be seen waiting well before it runs out. */
    private static final Duration WAITING_WITHIN = Duration.ofSeconds(1);

    @Autowired
    private DataSource dataSource;

    // --- a room without upcoming bookings ---

    @Test
    void shouldDeactivateRoomWithoutBookings() throws Exception {
        // given
        String adminToken = adminToken();
        long roomId = createRoom(adminToken, uniqueRoomName());

        // when / then
        deactivateRoom(adminToken, roomId)
                .andExpect(status().isNoContent());
    }

    @Test
    void shouldHideDeactivatedRoomFromTheList() throws Exception {
        // given: two new rooms, the newer one deactivated
        String adminToken = adminToken();
        long keptRoom = createRoom(adminToken, uniqueRoomName());
        long deactivatedRoom = createRoom(adminToken, uniqueRoomName());
        deactivateRoom(adminToken, deactivatedRoom)
                .andExpect(status().isNoContent());

        // when
        List<Long> listed = newestRoomIdsListed(registerAndLogin(uniqueEmail()));

        // then: listed newest first, both would be on the first page, but only the active one is
        assertThat(listed).contains(keptRoom).doesNotContain(deactivatedRoom);
    }

    @Test
    void shouldAnswerNotFoundWhenReadingOrUpdatingDeactivatedRoom() throws Exception {
        // given
        String adminToken = adminToken();
        long roomId = deactivatedRoom(adminToken);

        // when / then
        mockMvc.perform(get("/api/rooms/{id}", roomId).header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value(NOT_FOUND.formatted(roomId)));
        updateRoom(adminToken, roomId, uniqueRoomName())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value(NOT_FOUND.formatted(roomId)));
    }

    @Test
    void shouldNotBookDeactivatedRoom() throws Exception {
        // given
        long roomId = deactivatedRoom(adminToken());
        String userToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();

        // when / then
        book(userToken, roomId, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value(NOT_FOUND.formatted(roomId)));
        assertThat(bookingsStoredIn(roomId)).isZero();
    }

    @Test
    void shouldAnswerNotFoundWhenDeactivatingTwice() throws Exception {
        // given
        String adminToken = adminToken();
        long roomId = deactivatedRoom(adminToken);

        // when / then
        deactivateRoom(adminToken, roomId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value(NOT_FOUND.formatted(roomId)));
    }

    @Test
    void shouldDeactivateRoomWhoseOnlyBookingIsCancelled() throws Exception {
        // given
        String adminToken = adminToken();
        long roomId = createRoom(adminToken, uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        long bookingId = createBooking(userToken, roomId, at(day, "10:00"), at(day, "11:00"));
        cancelBooking(userToken, bookingId)
                .andExpect(status().isNoContent());

        // when / then
        deactivateRoom(adminToken, roomId)
                .andExpect(status().isNoContent());
    }

    @Test
    void shouldDeactivateRoomWhoseOnlyBookingIsPastAndKeepThatBookingInTheOwnersHistory() throws Exception {
        // given: yesterday's booking, written to the database because the API only books future slots
        String adminToken = adminToken();
        String roomName = uniqueRoomName();
        long roomId = createRoom(adminToken, roomName);
        String ownerEmail = uniqueEmail();
        String ownerToken = registerAndLogin(ownerEmail);
        long bookingId = insertBooking(ownerEmail, roomId,
                at(pastDay(), "10:00"), at(pastDay(), "11:00"), BookingStatus.CONFIRMED);

        // when / then
        deactivateRoom(adminToken, roomId)
                .andExpect(status().isNoContent());

        // then: the owner still sees the booking, with the room's name
        mockMvc.perform(get("/api/bookings/my").header(HttpHeaders.AUTHORIZATION, ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(bookingId))
                .andExpect(jsonPath("$.content[0].roomName").value(roomName))
                .andExpect(jsonPath("$.content[0].status").value("CONFIRMED"));
    }

    // --- a room with upcoming bookings ---

    @Test
    void shouldRefuseToDeactivateRoomWithUpcomingBookingAndKeepItBookable() throws Exception {
        // given: 10:00-11:00 is booked
        String adminToken = adminToken();
        long roomId = createRoom(adminToken, uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        createBooking(userToken, roomId, at(day, "10:00"), at(day, "11:00"));

        // when / then
        deactivateRoom(adminToken, roomId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(HAS_UPCOMING_BOOKINGS.formatted(roomId)));

        // then: the room is still there and can still be booked
        mockMvc.perform(get("/api/rooms/{id}", roomId).header(HttpHeaders.AUTHORIZATION, userToken))
                .andExpect(status().isOk());
        book(userToken, roomId, at(day, "12:00"), at(day, "13:00"))
                .andExpect(status().isCreated());
    }

    @Test
    void shouldRefuseToDeactivateRoomWithBookingInProgress() throws Exception {
        // given: a booking that started an hour ago and ends in an hour
        String adminToken = adminToken();
        long roomId = createRoom(adminToken, uniqueRoomName());
        String ownerEmail = uniqueEmail();
        registerAndLogin(ownerEmail);
        Instant now = Instant.now();
        insertBooking(ownerEmail, roomId,
                now.minus(Duration.ofHours(1)), now.plus(Duration.ofHours(1)), BookingStatus.CONFIRMED);

        // when / then
        deactivateRoom(adminToken, roomId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(HAS_UPCOMING_BOOKINGS.formatted(roomId)));
    }

    // --- names ---

    @Test
    void shouldLetNewRoomTakeTheNameOfADeactivatedRoom() throws Exception {
        // given
        String adminToken = adminToken();
        String name = uniqueRoomName();
        deactivateRoom(adminToken, createRoom(adminToken, name))
                .andExpect(status().isNoContent());

        // when / then
        postRoom(adminToken, name)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(name));
    }

    @Test
    void shouldStillRejectSecondActiveRoomWithTheSameNameIgnoringCase() throws Exception {
        // given: the name of a deactivated room has been taken by a new room
        String adminToken = adminToken();
        String name = uniqueRoomName();
        deactivateRoom(adminToken, createRoom(adminToken, name))
                .andExpect(status().isNoContent());
        createRoom(adminToken, name);

        // when / then
        postRoom(adminToken, name.toUpperCase())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(
                        "Room with name '%s' already exists".formatted(name.toUpperCase())));
    }

    @Test
    void shouldKeepNamesUniqueAmongActiveRoomsInTheDatabaseItself() {
        // given: an inactive and an active room that share a name, which the partial index allows
        String name = uniqueRoomName();
        insertRoom(name, false);
        insertRoom(name.toUpperCase(), true);

        // when / then: a second active room with that name breaks the index, without any check in the service
        assertThatThrownBy(() -> insertRoom(name.toLowerCase(), true))
                .isInstanceOf(DuplicateKeyException.class);
    }

    // --- access ---

    @Test
    void shouldForbidUserToDeactivateRoomAndKeepItActive() throws Exception {
        // given
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());

        // when / then
        deactivateRoom(userToken, roomId)
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/rooms/{id}", roomId).header(HttpHeaders.AUTHORIZATION, userToken))
                .andExpect(status().isOk());
    }

    @Test
    void shouldRejectDeactivatingWithoutToken() throws Exception {
        // given
        long roomId = createRoom(adminToken(), uniqueRoomName());

        // when / then
        mockMvc.perform(delete("/api/rooms/{id}", roomId))
                .andExpect(status().isUnauthorized());
    }

    // --- concurrent requests ---

    @Test
    void shouldKeepRoomDeactivatedWhenAnUpdateReadItBeforeTheDeactivationFinished() throws Exception {
        // given
        String adminToken = adminToken();
        long roomId = createRoom(adminToken, uniqueRoomName());

        // when: an update reads the room while its deactivation is in progress, and writes after it
        RaceOutcome outcome = updateRoomReadDuringDeactivation(adminToken, roomId);

        // then: the deactivation went through, and the update did not bring the room back
        assertThat(outcome.deactivationStatus()).isEqualTo(204);
        int roomStatus = statusOf(mockMvc.perform(get("/api/rooms/{id}", roomId)
                .header(HttpHeaders.AUTHORIZATION, adminToken)));
        assertThat(roomStatus).as("GET of the room after the update, which answered %d", outcome.updateStatus())
                .isEqualTo(404);
    }

    // --- helpers ---

    private ResultActions deactivateRoom(String token, long roomId) throws Exception {
        return mockMvc.perform(delete("/api/rooms/{id}", roomId).header(HttpHeaders.AUTHORIZATION, token));
    }

    /** Creates a room, deactivates it and returns its id. */
    private long deactivatedRoom(String adminToken) throws Exception {
        long roomId = createRoom(adminToken, uniqueRoomName());
        deactivateRoom(adminToken, roomId)
                .andExpect(status().isNoContent());
        return roomId;
    }

    private ResultActions postRoom(String token, String name) throws Exception {
        return mockMvc.perform(post("/api/rooms")
                .header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(roomJson(name, 8)));
    }

    private ResultActions updateRoom(String token, long roomId, String name) throws Exception {
        return mockMvc.perform(put("/api/rooms/{id}", roomId)
                .header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(roomJson(name, 12)));
    }

    /** The ids on the first page of GET /api/rooms, newest room first. */
    private List<Long> newestRoomIdsListed(String token) throws Exception {
        String body = mockMvc.perform(get("/api/rooms")
                        .param("sort", "id,desc")
                        .header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<Number> ids = JsonPath.read(body, "$.content[*].id");
        return ids.stream().map(Number::longValue).toList();
    }

    /** Writes a room straight to the database, past the service's name check. */
    private void insertRoom(String name, boolean active) {
        jdbcClient.sql("INSERT INTO rooms (name, capacity, active) VALUES (?, 8, ?)")
                .params(name, active)
                .update();
    }

    private record RaceOutcome(int deactivationStatus, int updateStatus) {
    }

    /**
     * Makes an update read the room while a deactivation of it is in progress:
     * 1. another transaction locks the bookings table;
     * 2. the deactivation locks the room, then waits to read the room's bookings;
     * 3. the update reads the room, still active, then waits for the room's row to write its change;
     * 4. once both wait, the bookings table is released, the deactivation finishes, then the update.
     */
    private RaceOutcome updateRoomReadDuringDeactivation(String adminToken, long roomId) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> deactivation;
            Future<Integer> update;
            try (TableLock lock = lockBookingsTableInOpenTransaction()) {
                deactivation = executor.submit(() -> statusOf(deactivateRoom(adminToken, roomId)));
                await().atMost(WAITING_WITHIN).until(() -> requestsWaitingForALock() == 1);
                update = executor.submit(() -> statusOf(updateRoom(adminToken, roomId, uniqueRoomName())));
                await().atMost(WAITING_WITHIN).until(() -> requestsWaitingForALock() == 2);
            }
            return new RaceOutcome(deactivation.get(10, TimeUnit.SECONDS), update.get(10, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
    }

    private static int statusOf(ResultActions response) {
        return response.andReturn().getResponse().getStatus();
    }

    /** Connections of this database whose current statement waits for a lock. */
    private long requestsWaitingForALock() {
        return jdbcClient.sql("""
                        SELECT COUNT(*) FROM pg_stat_activity
                        WHERE datname = current_database()
                          AND backend_type = 'client backend'
                          AND wait_event_type = 'Lock'""")
                .query(Long.class)
                .single();
    }

    /**
     * Locks the bookings table against reads, from a separate connection, and keeps the transaction
     * open until the returned lock is closed.
     */
    private TableLock lockBookingsTableInOpenTransaction() throws SQLException {
        Connection connection = dataSource.getConnection();
        connection.setAutoCommit(false);
        try (Statement lock = connection.createStatement()) {
            lock.execute("LOCK TABLE bookings IN ACCESS EXCLUSIVE MODE");
        }
        return new TableLock(connection);
    }

    /** Closing it ends the transaction, which releases the lock. */
    private record TableLock(Connection connection) implements AutoCloseable {

        @Override
        public void close() throws SQLException {
            connection.rollback();
            connection.close();
        }
    }
}
