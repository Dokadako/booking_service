package com.dokadako.booking.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.ResultActions;

import com.dokadako.booking.AbstractIntegrationTest;

class BookingOverlapIntegrationTest extends AbstractIntegrationTest {

    private static final int RACING_USERS = 10;

    /**
     * Without the room lock, 2-5% of ten-way races go wrong: the inserts deadlock inside PostgreSQL
     * and the losers get 503 instead of 409 (measured: 6 of 300, 5 of 107 and 29 of 600 races).
     * Even at 2%, 150 rounds catch that regression with about 95% probability (1 - 0.98^150).
     */
    private static final int ROUNDS = 150;

    /** lock_timeout is 2 s in application-test.yml; the rest is margin for a slow machine. */
    private static final Duration LOCK_TIMEOUT_WITH_MARGIN = Duration.ofSeconds(5);

    private static final String ALREADY_BOOKED = "Room is already booked for this time";
    private static final String SERVER_BUSY =
            "The server is busy with other requests for the same data, please try again";
    private static final String CREATED = HttpStatus.CREATED.toString();
    private static final String CONFLICT = HttpStatus.CONFLICT.toString();

    @Autowired
    private DataSource dataSource;

    // --- concurrent requests ---

    @Test
    void shouldCreateExactlyOneBookingWhenTenUsersBookTheSameSlotAtOnce() throws Exception {
        // given: ten users who all want 10:00-11:00
        String adminToken = adminToken();
        List<String> userTokens = registerUsersAndLogin(RACING_USERS);
        LocalDate day = bookableDay();

        for (int round = 1; round <= ROUNDS; round++) {
            long roomId = createRoom(adminToken, uniqueRoomName());
            List<BookingAttempt> sameRoomForAll = userTokens.stream()
                    .map(userToken -> new BookingAttempt(userToken, roomId, at(day, "10:00"), at(day, "11:00")))
                    .toList();

            // when: in every round, all ten ask for a fresh room at the same moment
            List<String> outcomes = bookAllAtOnce(sameRoomForAll);

            // then: one winner, everyone else told the slot is taken, and one booking stored
            assertThat(outcomes).as("outcomes in round %d", round)
                    .containsOnly(CREATED, CONFLICT)
                    .containsOnlyOnce(CREATED);
            assertThat(bookingsStoredIn(roomId)).as("bookings stored in round %d", round)
                    .isEqualTo(1);
        }
    }

    @Test
    void shouldCreateEveryBookingWhenTenUsersBookDifferentRoomsForTheSameSlotAtOnce() throws Exception {
        // given: ten users, each with a room of their own, all for 10:00-11:00
        String adminToken = adminToken();
        LocalDate day = bookableDay();
        List<BookingAttempt> ownRoomEach = new ArrayList<>();
        for (String userToken : registerUsersAndLogin(RACING_USERS)) {
            long roomId = createRoom(adminToken, uniqueRoomName());
            ownRoomEach.add(new BookingAttempt(userToken, roomId, at(day, "10:00"), at(day, "11:00")));
        }

        // when: all requests are released at the same moment
        List<String> outcomes = bookAllAtOnce(ownRoomEach);

        // then: a booking of one room never fails because of another room
        assertThat(outcomes).hasSize(RACING_USERS).containsOnly(CREATED);
        for (BookingAttempt attempt : ownRoomEach) {
            assertThat(bookingsStoredIn(attempt.roomId())).as("bookings stored in room %d", attempt.roomId())
                    .isEqualTo(1);
        }
    }

    @Test
    void shouldAnswerServiceUnavailableWhenRoomStaysLockedLongerThanLockTimeout() throws Exception {
        // given: another transaction has locked the room and does not finish
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        try (RoomLock lock = lockRoomInOpenTransaction(roomId)) {

            // when: the booking request has to wait for that lock
            ResultActions response = assertTimeoutPreemptively(LOCK_TIMEOUT_WITH_MARGIN,
                    () -> book(userToken, roomId, at(day, "10:00"), at(day, "11:00")));

            // then: it gives up after lock_timeout and asks the client to try again
            response.andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.detail").value(SERVER_BUSY));
        }
        assertThat(bookingsStoredIn(roomId)).isZero();
    }

    // --- which slots count as an overlap with an existing 10:00-11:00 booking ---

    @ParameterizedTest(name = "{0}: {1}-{2}")
    @MethodSource("slotsOverlappingTenToEleven")
    void shouldRejectBookingThatOverlapsAnotherUsersBookingAndSaveNothing(String overlap, String from, String to)
            throws Exception {
        // given: the owner has booked 10:00-11:00
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String ownerToken = registerAndLogin(uniqueEmail());
        String otherToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        book(ownerToken, roomId, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isCreated());

        // when / then: another user asks for an overlapping slot in the same room
        book(otherToken, roomId, at(day, from), at(day, to))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(HttpStatus.CONFLICT.value()))
                .andExpect(jsonPath("$.detail").value(ALREADY_BOOKED));

        // then: only the owner's booking is stored
        assertThat(bookingsStoredIn(roomId)).isEqualTo(1);
    }

    static Stream<Arguments> slotsOverlappingTenToEleven() {
        return Stream.of(
                Arguments.of("identical slot", "10:00", "11:00"),
                Arguments.of("starts inside", "10:30", "11:30"),
                Arguments.of("ends inside", "09:30", "10:30"),
                Arguments.of("fully contains it", "09:00", "12:00"),
                Arguments.of("fully inside it", "10:15", "10:45"),
                Arguments.of("same start, ends earlier", "10:00", "10:15"),
                Arguments.of("starts later, same end", "10:45", "11:00"),
                Arguments.of("only the first 15 minutes overlap", "09:15", "10:15"),
                Arguments.of("only the last 15 minutes overlap", "10:45", "11:45"));
    }

    @ParameterizedTest(name = "{0}: {1}-{2}")
    @MethodSource("slotsTouchingTenToEleven")
    void shouldAllowBookingThatOnlyTouchesExistingBooking(String neighbour, String from, String to)
            throws Exception {
        // given: the owner has booked 10:00-11:00
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String ownerToken = registerAndLogin(uniqueEmail());
        String otherToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        book(ownerToken, roomId, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isCreated());

        // when / then: the end is exclusive, so a booking that ends at 10:00 or starts at 11:00 fits
        book(otherToken, roomId, at(day, from), at(day, to))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.roomId").value(roomId))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        // then: both bookings are stored
        assertThat(bookingsStoredIn(roomId)).isEqualTo(2);
    }

    static Stream<Arguments> slotsTouchingTenToEleven() {
        return Stream.of(
                Arguments.of("back-to-back before", "09:00", "10:00"),
                Arguments.of("back-to-back after", "11:00", "12:00"));
    }

    @Test
    void shouldAllowSameSlotInDifferentRoom() throws Exception {
        // given: 10:00-11:00 is booked in one room
        String adminToken = adminToken();
        long bookedRoom = createRoom(adminToken, uniqueRoomName());
        long freeRoom = createRoom(adminToken, uniqueRoomName());
        String ownerToken = registerAndLogin(uniqueEmail());
        String otherToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        book(ownerToken, bookedRoom, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isCreated());

        // when / then: the same hour in another room is free
        book(otherToken, freeRoom, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.roomId").value(freeRoom));

        // then: one booking in each room
        assertThat(bookingsStoredIn(bookedRoom)).isEqualTo(1);
        assertThat(bookingsStoredIn(freeRoom)).isEqualTo(1);
    }

    @Test
    void shouldRejectUserDoubleBookingTheirOwnSlot() throws Exception {
        // given: the user has booked 10:00-11:00
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        book(userToken, roomId, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isCreated());

        // when / then: the same user sends the very same request again
        book(userToken, roomId, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(ALREADY_BOOKED));

        // then: still only the first booking
        assertThat(bookingsStoredIn(roomId)).isEqualTo(1);
    }

    @Test
    void shouldAllowBookingSlotWhoseOnlyBookingIsCancelled() throws Exception {
        // given: 10:00-11:00 has a booking, but it is cancelled
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String email = uniqueEmail();
        String userToken = registerAndLogin(email);
        LocalDate day = bookableDay();
        insertCancelledBooking(email, roomId, at(day, "10:00"), at(day, "11:00"));

        // when / then: neither the overlap check nor the database constraint counts it
        book(userToken, roomId, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isCreated());

        // then: the cancelled and the new booking are both stored
        assertThat(bookingsStoredIn(roomId)).isEqualTo(2);
    }

    // --- helpers ---

    private record BookingAttempt(String token, long roomId, Instant startsAt, Instant endsAt) {
    }

    /**
     * Sends every attempt from its own thread, all released at the same moment, and returns how
     * each one ended, in the order of the attempts.
     */
    private List<String> bookAllAtOnce(List<BookingAttempt> attempts) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(attempts.size());
        try {
            CountDownLatch ready = new CountDownLatch(attempts.size());
            CountDownLatch go = new CountDownLatch(1);
            List<Future<String>> pending = new ArrayList<>();
            for (BookingAttempt attempt : attempts) {
                pending.add(executor.submit(() -> {
                    ready.countDown();
                    go.await();
                    return bookAndDescribeOutcome(attempt);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).as("all threads ready to send").isTrue();
            go.countDown();
            List<String> outcomes = new ArrayList<>();
            for (Future<String> outcome : pending) {
                outcomes.add(outcome.get(10, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * Sends one booking request and says how it ended: the status, such as "409 CONFLICT", or the
     * exception the app did not handle, such as "threw IllegalStateException".
     */
    private String bookAndDescribeOutcome(BookingAttempt attempt) {
        try {
            int status = book(attempt.token(), attempt.roomId(), attempt.startsAt(), attempt.endsAt())
                    .andReturn().getResponse().getStatus();
            return HttpStatus.valueOf(status).toString();
        } catch (Exception ex) {
            // MockMvc rethrows an exception the app did not handle, wrapped in a ServletException
            Throwable unhandled = ex.getCause() != null ? ex.getCause() : ex;
            return "threw " + unhandled.getClass().getSimpleName();
        }
    }

    private List<String> registerUsersAndLogin(int count) throws Exception {
        List<String> userTokens = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            userTokens.add(registerAndLogin(uniqueEmail()));
        }
        return userTokens;
    }

    /** Writes the booking straight to the database, because the API cannot cancel bookings yet. */
    private void insertCancelledBooking(String userEmail, long roomId, Instant startsAt, Instant endsAt) {
        jdbcClient.sql("""
                        INSERT INTO bookings (room_id, user_id, starts_at, ends_at, status, created_at)
                        SELECT ?, id, ?, ?, 'CANCELLED', now() FROM users WHERE email = ?""")
                .params(roomId, startsAt.atOffset(ZoneOffset.UTC), endsAt.atOffset(ZoneOffset.UTC), userEmail)
                .update();
    }

    /**
     * Takes the same row lock on the room that a booking in progress holds, from a separate
     * connection, and keeps its transaction open until the returned lock is closed.
     */
    private RoomLock lockRoomInOpenTransaction(long roomId) throws SQLException {
        Connection connection = dataSource.getConnection();
        connection.setAutoCommit(false);
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT id FROM rooms WHERE id = ? FOR NO KEY UPDATE")) {
            select.setLong(1, roomId);
            select.executeQuery();
        }
        return new RoomLock(connection);
    }

    /** Closing it ends the transaction, which releases the lock. */
    private record RoomLock(Connection connection) implements AutoCloseable {

        @Override
        public void close() throws SQLException {
            connection.rollback();
            connection.close();
        }
    }
}
