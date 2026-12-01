package com.dokadako.booking.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import com.dokadako.booking.AbstractIntegrationTest;
import com.dokadako.booking.booking.BookingStatus;

class RoomDeactivationIntegrationTest extends AbstractIntegrationTest {

    private static final String HAS_UPCOMING_BOOKINGS = "Room %d has upcoming bookings; cancel them first";
    private static final String ROOM_NOT_FOUND = "Room %d not found";
    private static final String CREATED = HttpStatus.CREATED.toString();
    private static final String NO_CONTENT = HttpStatus.NO_CONTENT.toString();
    private static final String NOT_FOUND = HttpStatus.NOT_FOUND.toString();
    private static final String CONFLICT = HttpStatus.CONFLICT.toString();

    // --- a room without bookings that have yet to start ---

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
                .andExpect(jsonPath("$.detail").value(ROOM_NOT_FOUND.formatted(roomId)));
        updateRoom(adminToken, roomId, uniqueRoomName())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value(ROOM_NOT_FOUND.formatted(roomId)));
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
                .andExpect(jsonPath("$.detail").value(ROOM_NOT_FOUND.formatted(roomId)));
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
                .andExpect(jsonPath("$.detail").value(ROOM_NOT_FOUND.formatted(roomId)));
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
        long bookingId = insertPastBooking(ownerEmail, roomId);

        // when / then
        deactivateRoom(adminToken, roomId)
                .andExpect(status().isNoContent());

        // then: the owner still sees the booking, with the room's name
        expectOnlyBookingSeenByOwner(ownerToken, bookingId, roomName);
    }

    @Test
    void shouldDeactivateRoomWhoseOnlyBookingIsInProgressAndKeepThatBookingInTheOwnersHistory() throws Exception {
        // given: a meeting that started an hour ago; it cannot be cancelled any more, so it does not block
        String adminToken = adminToken();
        String roomName = uniqueRoomName();
        long roomId = createRoom(adminToken, roomName);
        String ownerEmail = uniqueEmail();
        String ownerToken = registerAndLogin(ownerEmail);
        long bookingId = insertBookingInProgress(ownerEmail, roomId);

        // when / then
        deactivateRoom(adminToken, roomId)
                .andExpect(status().isNoContent());

        // then: the room is no longer listed; as the newest room it would come first if it were
        assertThat(newestRoomIdsListed(ownerToken)).doesNotContain(roomId);

        // then: the meeting still shows in the owner's history
        expectOnlyBookingSeenByOwner(ownerToken, bookingId, roomName);
    }

    // --- a room with bookings that have yet to start ---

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
    void shouldListExactlyTheBookingsThatHaveNotStartedSoonestFirst() throws Exception {
        // given: one booking of every kind; of the two ahead, the later one was booked first
        String adminToken = adminToken();
        long roomId = createRoom(adminToken, uniqueRoomName());
        String ownerEmail = uniqueEmail();
        String ownerToken = registerAndLogin(ownerEmail);
        LocalDate day = bookableDay();
        long later = createBooking(ownerToken, roomId, at(day, "14:00"), at(day, "15:00"));
        long soonest = createBooking(ownerToken, roomId, at(day, "10:00"), at(day, "11:00"));
        long cancelled = createBooking(ownerToken, roomId, at(day, "12:00"), at(day, "13:00"));
        cancelBooking(ownerToken, cancelled)
                .andExpect(status().isNoContent());
        insertPastBooking(ownerEmail, roomId);
        insertBookingInProgress(ownerEmail, roomId);

        // when
        List<Long> listed = bookingIdsBlockingDeactivation(adminToken, roomId);

        // then: neither the cancelled, the past nor the one in progress
        assertThat(listed).containsExactly(soonest, later);
    }

    @Test
    void shouldDeactivateRoomOnceAdminHasCancelledTheBookingsTheRefusalListed() throws Exception {
        // given: two bookings ahead, so the first attempt is refused and lists both
        String adminToken = adminToken();
        long roomId = createRoom(adminToken, uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        createBooking(userToken, roomId, at(day, "10:00"), at(day, "11:00"));
        createBooking(userToken, roomId, at(day, "12:00"), at(day, "13:00"));
        List<Long> blocking = bookingIdsBlockingDeactivation(adminToken, roomId);
        assertThat(blocking).hasSize(2);

        // when: the admin cancels each of them
        for (long bookingId : blocking) {
            cancelBooking(adminToken, bookingId)
                    .andExpect(status().isNoContent());
        }

        // then
        deactivateRoom(adminToken, roomId)
                .andExpect(status().isNoContent());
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

    // --- concurrent requests: each takes the room's lock first, so they run one after the other ---

    @Test
    void shouldAnswerNotFoundToAnUpdateThatWaitedForTheDeactivation() throws Exception {
        // given
        String adminToken = adminToken();
        long roomId = createRoom(adminToken, uniqueRoomName());
        Request deactivation = () -> deactivateRoom(adminToken, roomId);
        Request update = () -> updateRoom(adminToken, roomId, uniqueRoomName());

        // when: the deactivation gets the room's lock first, the update waits for it
        Outcomes outcomes = sendBothBehind(lockRoomInOpenTransaction(roomId), deactivation, update);

        // then: granted the lock, the update re-reads the row, finds no active room and writes nothing
        assertThat(outcomes.first().status()).as("deactivation").isEqualTo(NO_CONTENT);
        assertThat(outcomes.second().status()).as("update").isEqualTo(NOT_FOUND);
        assertThat(outcomes.second().detail()).isEqualTo(ROOM_NOT_FOUND.formatted(roomId));
        mockMvc.perform(get("/api/rooms/{id}", roomId).header(HttpHeaders.AUTHORIZATION, adminToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void shouldAnswerNotFoundToABookingThatWaitedForTheDeactivation() throws Exception {
        // given
        String adminToken = adminToken();
        long roomId = createRoom(adminToken, uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        Request deactivation = () -> deactivateRoom(adminToken, roomId);
        Request booking = () -> book(userToken, roomId, at(day, "10:00"), at(day, "11:00"));

        // when: the deactivation gets the room's lock first, the booking waits for it
        Outcomes outcomes = sendBothBehind(lockRoomInOpenTransaction(roomId), deactivation, booking);

        // then: granted the lock, the booking finds no active room, so nobody holds a booking in a deactivated room
        assertThat(outcomes.first().status()).as("deactivation").isEqualTo(NO_CONTENT);
        assertThat(outcomes.second().status()).as("booking").isEqualTo(NOT_FOUND);
        assertThat(bookingsStoredIn(roomId)).isZero();
    }

    @Test
    void shouldRefuseDeactivationThatWaitedForABookingAndListThatBooking() throws Exception {
        // given
        String adminToken = adminToken();
        long roomId = createRoom(adminToken, uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        Request booking = () -> book(userToken, roomId, at(day, "10:00"), at(day, "11:00"));
        Request deactivation = () -> deactivateRoom(adminToken, roomId);

        // when: the booking gets the room's lock first, the deactivation waits for it
        Outcomes outcomes = sendBothBehind(lockRoomInOpenTransaction(roomId), booking, deactivation);

        // then: the deactivation looks for bookings only once it has the lock, and finds the new one
        assertThat(outcomes.first().status()).as("booking").isEqualTo(CREATED);
        assertThat(outcomes.second().status()).as("deactivation").isEqualTo(CONFLICT);
        assertThat(idsAt(outcomes.second().body(), "$.bookingIds")).containsExactly(outcomes.first().id());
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

    /** Tries to deactivate the room, expects the refusal and returns the booking ids it lists. */
    private List<Long> bookingIdsBlockingDeactivation(String adminToken, long roomId) throws Exception {
        String refusal = deactivateRoom(adminToken, roomId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(HAS_UPCOMING_BOOKINGS.formatted(roomId)))
                .andReturn().getResponse().getContentAsString();
        return idsAt(refusal, "$.bookingIds");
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
        return idsAt(body, "$.content[*].id");
    }

    /** GET /api/bookings/my lists just this one confirmed booking, with the room's name. */
    private void expectOnlyBookingSeenByOwner(String ownerToken, long bookingId, String roomName) throws Exception {
        mockMvc.perform(get("/api/bookings/my").header(HttpHeaders.AUTHORIZATION, ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(bookingId))
                .andExpect(jsonPath("$.content[0].roomName").value(roomName))
                .andExpect(jsonPath("$.content[0].status").value(BookingStatus.CONFIRMED.name()));
    }

    /** Writes a room straight to the database, past the service's name check. */
    private void insertRoom(String name, boolean active) {
        jdbcClient.sql("INSERT INTO rooms (name, capacity, active) VALUES (?, 8, ?)")
                .params(name, active)
                .update();
    }
}
