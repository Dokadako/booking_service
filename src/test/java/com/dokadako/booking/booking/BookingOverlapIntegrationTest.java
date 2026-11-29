package com.dokadako.booking.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.ResultActions;

import com.dokadako.booking.AbstractIntegrationTest;

class BookingOverlapIntegrationTest extends AbstractIntegrationTest {

    private static final int RACING_USERS = 10;

    /**
     * Without the room lock, 2-5% of ten-way races ended in a database deadlock and a 500
     * (6 of 300 races in one measurement, 5 of 107 in another). Even at 2%, 150 rounds catch
     * that regression with about 95% probability (1 - 0.98^150).
     */
    private static final int ROUNDS = 150;

    private static final String ALREADY_BOOKED = "Room is already booked for this time";
    private static final String CREATED = HttpStatus.CREATED.toString();
    private static final String CONFLICT = HttpStatus.CONFLICT.toString();

    @Autowired
    private JdbcClient jdbcClient;

    // --- concurrent requests ---

    @Test
    void shouldCreateExactlyOneBookingWhenTenUsersBookTheSameSlotAtOnce() throws Exception {
        // given: ten users who all want 10:00-11:00
        String admin = adminToken();
        List<String> users = registerUsers(RACING_USERS);
        LocalDate day = bookableDay();

        for (int round = 1; round <= ROUNDS; round++) {
            long roomId = createRoom(admin, uniqueRoomName());
            List<BookingAttempt> sameRoomForAll = users.stream()
                    .map(user -> new BookingAttempt(user, roomId, at(day, "10:00"), at(day, "11:00")))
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
        String admin = adminToken();
        LocalDate day = bookableDay();
        List<BookingAttempt> ownRoomEach = new ArrayList<>();
        for (String user : registerUsers(RACING_USERS)) {
            long roomId = createRoom(admin, uniqueRoomName());
            ownRoomEach.add(new BookingAttempt(user, roomId, at(day, "10:00"), at(day, "11:00")));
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
    void shouldRejectOverlappingBookingOfSameRoom() throws Exception {
        // given: 10:00-11:00 is booked
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String user = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        book(user, roomId, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isCreated());

        // when / then: 10:30-11:30 overlaps it
        book(user, roomId, at(day, "10:30"), at(day, "11:30"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(ALREADY_BOOKED));
    }

    // --- which slots count as an overlap with an existing 10:00-11:00 booking ---

    @ParameterizedTest(name = "{0}: {1}-{2}")
    @MethodSource("slotsOverlappingTenToEleven")
    void shouldRejectBookingThatOverlapsAnotherUsersBookingAndSaveNothing(String overlap, String from, String to)
            throws Exception {
        // given: the owner has booked 10:00-11:00
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String owner = registerAndLogin(uniqueEmail());
        String other = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        book(owner, roomId, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isCreated());

        // when / then: another user asks for an overlapping slot in the same room
        book(other, roomId, at(day, from), at(day, to))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(HttpStatus.CONFLICT.value()))
                .andExpect(jsonPath("$.detail").value(ALREADY_BOOKED));

        // then: the rejected request left nothing behind and the existing booking is still there
        expectBookingCount(other, 0);
        expectBookingCount(owner, 1);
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
        String owner = registerAndLogin(uniqueEmail());
        String other = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        book(owner, roomId, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isCreated());

        // when / then: the end is exclusive, so a booking that ends at 10:00 or starts at 11:00 fits
        book(other, roomId, at(day, from), at(day, to))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.roomId").value(roomId))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        // then: both bookings are stored
        expectBookingCount(other, 1);
        expectBookingCount(owner, 1);
    }

    static Stream<Arguments> slotsTouchingTenToEleven() {
        return Stream.of(
                Arguments.of("back-to-back before", "09:00", "10:00"),
                Arguments.of("back-to-back after", "11:00", "12:00"));
    }

    @Test
    void shouldAllowSameSlotInDifferentRoom() throws Exception {
        // given: 10:00-11:00 is booked in one room
        String admin = adminToken();
        long bookedRoom = createRoom(admin, uniqueRoomName());
        long freeRoom = createRoom(admin, uniqueRoomName());
        String owner = registerAndLogin(uniqueEmail());
        String other = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        book(owner, bookedRoom, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isCreated());

        // when / then: the same hour in another room is free
        book(other, freeRoom, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.roomId").value(freeRoom));

        // then
        expectBookingCount(other, 1);
        expectBookingCount(owner, 1);
    }

    @Test
    void shouldRejectUserDoubleBookingTheirOwnSlot() throws Exception {
        // given: the user has booked 10:00-11:00
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String user = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        book(user, roomId, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isCreated());

        // when / then: the same user sends the very same request again
        book(user, roomId, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(ALREADY_BOOKED));

        // then: still only the first booking
        expectBookingCount(user, 1);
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
     * exception the app did not handle, such as "threw CannotAcquireLockException, SQLState 40P01".
     */
    private String bookAndDescribeOutcome(BookingAttempt attempt) {
        try {
            int status = book(attempt.token(), attempt.roomId(), attempt.startsAt(), attempt.endsAt())
                    .andReturn().getResponse().getStatus();
            return HttpStatus.valueOf(status).toString();
        } catch (Exception ex) {
            // MockMvc wraps an exception the app did not handle in a ServletException
            Throwable unhandled = ex.getCause() != null ? ex.getCause() : ex;
            String sqlState = NestedExceptionUtils.getMostSpecificCause(ex) instanceof SQLException sql
                    ? ", SQLState " + sql.getSQLState()
                    : "";
            return "threw " + unhandled.getClass().getSimpleName() + sqlState;
        }
    }

    /** Counts the rows in the database itself, so the check does not depend on what the API reports. */
    private long bookingsStoredIn(long roomId) {
        return jdbcClient.sql("SELECT COUNT(*) FROM bookings WHERE room_id = ?")
                .param(roomId)
                .query(Long.class)
                .single();
    }

    private List<String> registerUsers(int count) throws Exception {
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            tokens.add(registerAndLogin(uniqueEmail()));
        }
        return tokens;
    }

    private void expectBookingCount(String token, int expected) throws Exception {
        mockMvc.perform(get("/api/bookings/my").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page.totalElements").value(expected));
    }

    /**
     * The day after tomorrow in UTC: every time of that day is at least 24 hours ahead and well
     * within the 90-day horizon. Call it once per test so all times share the same day.
     */
    private static LocalDate bookableDay() {
        return LocalDate.now(ZoneOffset.UTC).plusDays(2);
    }

    /** A wall-clock time such as "10:00" on the given day, in UTC. */
    private static Instant at(LocalDate day, String time) {
        return day.atTime(LocalTime.parse(time)).toInstant(ZoneOffset.UTC);
    }

    private static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@test.local";
    }

    private static String uniqueRoomName() {
        return "Room " + UUID.randomUUID();
    }

    private ResultActions book(String token, long roomId, Instant startsAt, Instant endsAt)
            throws Exception {
        return mockMvc.perform(post("/api/bookings")
                .header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(bookingJson(roomId, startsAt, endsAt)));
    }

    private static String bookingJson(long roomId, Instant startsAt, Instant endsAt) {
        return """
                {"roomId": %d, "startsAt": "%s", "endsAt": "%s"}
                """.formatted(roomId, startsAt, endsAt);
    }
}
