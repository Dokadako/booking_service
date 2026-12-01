package com.dokadako.booking.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import com.dokadako.booking.AbstractIntegrationTest;
import com.jayway.jsonpath.JsonPath;

class BookingCancelIntegrationTest extends AbstractIntegrationTest {

    private static final String ALREADY_STARTED = "Booking has already started";
    private static final String NO_CONTENT = HttpStatus.NO_CONTENT.toString();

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
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo(BookingStatus.CANCELLED);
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
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo(BookingStatus.CANCELLED);
    }

    @Test
    void shouldRefuseToCancelBookingThatHasAlreadyStarted() throws Exception {
        // given: a booking in progress, written to the database because the API only books future slots
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String ownerEmail = uniqueEmail();
        String ownerToken = registerAndLogin(ownerEmail);
        long bookingId = insertBookingInProgress(ownerEmail, roomId);

        // when / then
        cancelBooking(ownerToken, bookingId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(ALREADY_STARTED));
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo(BookingStatus.CONFIRMED);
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
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo(BookingStatus.CONFIRMED);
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
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo(BookingStatus.CANCELLED);
    }

    @Test
    void shouldRejectCancellingWithoutToken() throws Exception {
        // given
        String ownerToken = registerAndLogin(uniqueEmail());
        long bookingId = bookInNewRoom(ownerToken);

        // when / then
        mockMvc.perform(delete("/api/bookings/{id}", bookingId))
                .andExpect(status().isUnauthorized());
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo(BookingStatus.CONFIRMED);
    }

    // --- concurrent requests ---

    @Test
    void shouldAnswerNoContentToBothWhenTwoCancelsCollide() throws Exception {
        // given: a booking the owner cancels twice at once, as with a double click
        String ownerToken = registerAndLogin(uniqueEmail());
        long bookingId = bookInNewRoom(ownerToken);
        Request cancel = () -> cancelBooking(ownerToken, bookingId);

        // when: both cancels are waiting for the booking's row lock before either can go on
        Outcomes outcomes = sendBothBehind(lockBookingInOpenTransaction(bookingId), cancel, cancel);

        // then: the second waits for the first, then finds the booking cancelled and has nothing to do
        assertThat(outcomes.statuses()).containsExactly(NO_CONTENT, NO_CONTENT);
        assertThat(statusSeenByOwner(ownerToken, bookingId)).isEqualTo(BookingStatus.CANCELLED);
    }

    // --- helpers ---

    /** Books 10:00-11:00 on a bookable day in a new room and returns the booking's id. */
    private long bookInNewRoom(String token) throws Exception {
        long roomId = createRoom(adminToken(), uniqueRoomName());
        LocalDate day = bookableDay();
        return createBooking(token, roomId, at(day, "10:00"), at(day, "11:00"));
    }

    /** The status the owner sees for the booking in GET /api/bookings/my. */
    private BookingStatus statusSeenByOwner(String ownerToken, long bookingId) throws Exception {
        String body = mockMvc.perform(get("/api/bookings/my").header(HttpHeaders.AUTHORIZATION, ownerToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> statuses = JsonPath.read(body, "$.content[?(@.id == %d)].status".formatted(bookingId));
        assertThat(statuses).as("booking %d in the owner's list", bookingId).hasSize(1);
        return BookingStatus.valueOf(statuses.getFirst());
    }
}
