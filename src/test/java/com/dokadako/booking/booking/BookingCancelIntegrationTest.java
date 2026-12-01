package com.dokadako.booking.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;

import com.dokadako.booking.AbstractIntegrationTest;
import com.jayway.jsonpath.JsonPath;

class BookingCancelIntegrationTest extends AbstractIntegrationTest {

    private static final String ALREADY_STARTED = "Booking has already started";
    private static final String CANCELLED = HttpStatus.NO_CONTENT.toString();
    private static final String CHANGED_BY_ANOTHER_REQUEST =
            "409 CONFLICT: The data was changed by another request, please reload and try again";

    /** lock_timeout is 2 s in application-test.yml: both cancels must be waiting well before it runs out. */
    private static final Duration BOTH_WAITING_WITHIN = Duration.ofSeconds(1);

    @Autowired
    private DataSource dataSource;

    // --- the owner ---

    @Test
    void shouldCancelOwnBookingAndShowItAsCancelled() throws Exception {
        // given
        String ownerToken = registerAndLogin(uniqueEmail());
        long bookingId = bookInNewRoom(ownerToken);

        // when / then
        cancelBooking(ownerToken, bookingId)
                .andExpect(status().isNoContent());

        // then: it stays in the owner's history
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo("CANCELLED");
    }

    @Test
    void shouldFreeTheSlotOfACancelledBooking() throws Exception {
        // given: the owner has booked 10:00-11:00 and cancelled it
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String ownerToken = registerAndLogin(uniqueEmail());
        String otherToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        long bookingId = createBooking(ownerToken, roomId, at(day, "10:00"), at(day, "11:00"));
        cancelBooking(ownerToken, bookingId)
                .andExpect(status().isNoContent());

        // when / then: someone else can book the very same slot
        book(otherToken, roomId, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isCreated());
    }

    @Test
    void shouldAnswerNoContentWhenCancellingTwice() throws Exception {
        // given
        String ownerToken = registerAndLogin(uniqueEmail());
        long bookingId = bookInNewRoom(ownerToken);
        cancelBooking(ownerToken, bookingId)
                .andExpect(status().isNoContent());

        // when / then
        cancelBooking(ownerToken, bookingId)
                .andExpect(status().isNoContent());
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo("CANCELLED");
    }

    @Test
    void shouldRefuseToCancelBookingThatHasAlreadyStarted() throws Exception {
        // given: a booking in progress, written to the database because the API only books future slots
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String ownerEmail = uniqueEmail();
        String ownerToken = registerAndLogin(ownerEmail);
        Instant now = Instant.now();
        long bookingId = insertBooking(ownerEmail, roomId,
                now.minus(Duration.ofHours(1)), now.plus(Duration.ofHours(1)), BookingStatus.CONFIRMED);

        // when / then
        cancelBooking(ownerToken, bookingId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(ALREADY_STARTED));
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo("CONFIRMED");
    }

    // --- anyone else ---

    @Test
    void shouldAnswerNotFoundWhenAnotherUserCancelsAndKeepTheBooking() throws Exception {
        // given
        String ownerToken = registerAndLogin(uniqueEmail());
        String otherToken = registerAndLogin(uniqueEmail());
        long bookingId = bookInNewRoom(ownerToken);

        // when / then: 404 like an unknown id, not 403, so other users' booking ids cannot be probed
        cancelBooking(otherToken, bookingId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Booking %d not found".formatted(bookingId)));

        // then
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo("CONFIRMED");
    }

    @Test
    void shouldAnswerNotFoundForUnknownBooking() throws Exception {
        // given
        String userToken = registerAndLogin(uniqueEmail());

        // when / then
        cancelBooking(userToken, Long.MAX_VALUE)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Booking %d not found".formatted(Long.MAX_VALUE)));
    }

    @Test
    void shouldLetAdminCancelSomeoneElsesBooking() throws Exception {
        // given
        String ownerToken = registerAndLogin(uniqueEmail());
        long bookingId = bookInNewRoom(ownerToken);

        // when / then
        cancelBooking(adminToken(), bookingId)
                .andExpect(status().isNoContent());
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo("CANCELLED");
    }

    @Test
    void shouldRejectCancellingWithoutToken() throws Exception {
        // given
        String ownerToken = registerAndLogin(uniqueEmail());
        long bookingId = bookInNewRoom(ownerToken);

        // when / then
        mockMvc.perform(delete("/api/bookings/{id}", bookingId))
                .andExpect(status().isUnauthorized());
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo("CONFIRMED");
    }

    // --- concurrent requests ---

    @Test
    void shouldCancelOnceAndAskTheOtherToReloadWhenTwoCancelsCollide() throws Exception {
        // given: a booking the owner is about to cancel twice, as with a double click
        String ownerToken = registerAndLogin(uniqueEmail());
        long bookingId = bookInNewRoom(ownerToken);

        // when: both cancels read the booking as CONFIRMED before either writes it
        List<String> outcomes = cancelTwiceAfterBothHaveReadIt(ownerToken, bookingId);

        // then: one cancels it; @Version stops the other, which gets 409 rather than a 500
        assertThat(outcomes).containsExactlyInAnyOrder(CANCELLED, CHANGED_BY_ANOTHER_REQUEST);
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo("CANCELLED");
    }

    // --- helpers ---

    /** Books 10:00-11:00 on a bookable day in a new room and returns the booking's id. */
    private long bookInNewRoom(String token) throws Exception {
        long roomId = createRoom(adminToken(), uniqueRoomName());
        LocalDate day = bookableDay();
        return createBooking(token, roomId, at(day, "10:00"), at(day, "11:00"));
    }

    /** The status the owner sees for the booking in GET /api/bookings/my. */
    private String statusSeenByOwner(String ownerToken, long bookingId) throws Exception {
        String body = mockMvc.perform(get("/api/bookings/my").header(HttpHeaders.AUTHORIZATION, ownerToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> statuses = JsonPath.read(body, "$.content[?(@.id == %d)].status".formatted(bookingId));
        assertThat(statuses).as("booking %d in the owner's list", bookingId).hasSize(1);
        return statuses.getFirst();
    }

    /**
     * Sends two cancels while another transaction holds the booking's row: both read it, then both
     * wait to write it. Once both are waiting, the row is released and they write one after the other.
     * Returns how each ended.
     */
    private List<String> cancelTwiceAfterBothHaveReadIt(String token, long bookingId) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<String>> pending = new ArrayList<>();
            try (BookingLock lock = lockBookingInOpenTransaction(bookingId)) {
                pending.add(executor.submit(() -> cancelAndDescribeOutcome(token, bookingId)));
                pending.add(executor.submit(() -> cancelAndDescribeOutcome(token, bookingId)));
                await().atMost(BOTH_WAITING_WITHIN).until(() -> bookingUpdatesWaitingForALock() == 2);
            }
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
     * Sends one cancel and says how it ended: the status, followed by the detail if there is one,
     * such as "409 CONFLICT: ...", or the exception the app did not handle, such as "threw ...".
     */
    private String cancelAndDescribeOutcome(String token, long bookingId) {
        try {
            MockHttpServletResponse response = cancelBooking(token, bookingId).andReturn().getResponse();
            String status = HttpStatus.valueOf(response.getStatus()).toString();
            String body = response.getContentAsString();
            return body.isEmpty() ? status : status + ": " + JsonPath.read(body, "$.detail");
        } catch (Exception ex) {
            // MockMvc rethrows an exception the app did not handle, wrapped in a ServletException
            Throwable unhandled = ex.getCause() != null ? ex.getCause() : ex;
            return "threw " + unhandled.getClass().getSimpleName();
        }
    }

    /** Connections whose current statement is an UPDATE of bookings that waits for a lock. */
    private long bookingUpdatesWaitingForALock() {
        return jdbcClient.sql("""
                        SELECT COUNT(*) FROM pg_stat_activity
                        WHERE datname = current_database()
                          AND wait_event_type = 'Lock'
                          AND query ILIKE 'update bookings%'""")
                .query(Long.class)
                .single();
    }

    /**
     * Takes the row lock an UPDATE of the booking needs, from a separate connection, and keeps its
     * transaction open until the returned lock is closed. Reading the row is not blocked.
     */
    private BookingLock lockBookingInOpenTransaction(long bookingId) throws SQLException {
        Connection connection = dataSource.getConnection();
        connection.setAutoCommit(false);
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT id FROM bookings WHERE id = ? FOR UPDATE")) {
            select.setLong(1, bookingId);
            select.executeQuery();
        }
        return new BookingLock(connection);
    }

    /** Closing it ends the transaction, which releases the lock. */
    private record BookingLock(Connection connection) implements AutoCloseable {

        @Override
        public void close() throws SQLException {
            connection.rollback();
            connection.close();
        }
    }
}
