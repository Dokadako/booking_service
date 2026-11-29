package com.dokadako.booking.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import com.dokadako.booking.AbstractIntegrationTest;
import com.jayway.jsonpath.JsonPath;

class BookingIntegrationTest extends AbstractIntegrationTest {

    /** The wire format of an Instant on a whole second: ISO-8601 in UTC, no fraction, "Z" suffix. */
    private static final DateTimeFormatter WIRE_FORMAT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

    private static final String MALFORMED_BODY =
            "Malformed request body; times must be ISO-8601 instants in UTC, e.g. 2026-11-02T09:00:00Z";

    // --- create ---

    @Test
    void shouldCreateBookingForAuthenticatedUser() throws Exception {
        // given
        String roomName = uniqueRoomName();
        long roomId = createRoom(adminToken(), roomName);
        String userToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        Instant startsAt = at(day, "11:00");
        Instant endsAt = at(day, "12:30");

        // when / then
        book(userToken, roomId, startsAt, endsAt)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.roomId").value(roomId))
                .andExpect(jsonPath("$.roomName").value(roomName))
                .andExpect(jsonPath("$.startsAt").value(WIRE_FORMAT.format(startsAt)))
                .andExpect(jsonPath("$.endsAt").value(WIRE_FORMAT.format(endsAt)))
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty());
    }

    @Test
    void shouldReturnNotFoundForUnknownRoom() throws Exception {
        // given
        String userToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();

        // when / then
        book(userToken, Long.MAX_VALUE, at(day, "10:00"), at(day, "11:00"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Room %d not found".formatted(Long.MAX_VALUE)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("timeRuleViolations")
    void shouldRejectBookingThatBreaksTimeRuleAndSaveNothing(String violation, Duration startOffset,
                                                            Duration endOffset, String expectedDetail)
            throws Exception {
        // given
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());
        Instant ten = at(bookableDay(), "10:00");

        // when / then
        book(userToken, roomId, ten.plus(startOffset), ten.plus(endOffset))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(expectedDetail));

        // then: nothing was saved
        assertThat(bookingsStoredIn(roomId)).isZero();
    }

    /** Offsets from 10:00 on the day after tomorrow, so minus three days is yesterday. */
    static Stream<Arguments> timeRuleViolations() {
        return Stream.of(
                Arguments.of("starts in the past",
                        Duration.ofDays(-3), Duration.ofDays(-3).plusHours(1),
                        "Booking must start in the future"),
                Arguments.of("ends before it starts",
                        Duration.ofHours(2), Duration.ofHours(1),
                        "Booking must start before it ends"),
                Arguments.of("not on a 15-minute boundary",
                        Duration.ofMinutes(10), Duration.ofMinutes(70),
                        "Booking must start and end on a 15-minute boundary"),
                Arguments.of("longer than 8 hours",
                        Duration.ZERO, Duration.ofHours(8).plusMinutes(15),
                        "Booking must last from 15 minutes to 8 hours"),
                Arguments.of("more than 90 days ahead",
                        Duration.ofDays(91), Duration.ofDays(91).plusHours(1),
                        "Booking can start at most 90 days ahead"));
    }

    @Test
    void shouldRejectRequestWithAllFieldsMissing() throws Exception {
        // given
        String userToken = registerAndLogin(uniqueEmail());

        // when / then
        mockMvc.perform(post("/api/bookings")
                        .header(HttpHeaders.AUTHORIZATION, userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Validation failed"))
                .andExpect(jsonPath("$.errors.roomId").exists())
                .andExpect(jsonPath("$.errors.startsAt").exists())
                .andExpect(jsonPath("$.errors.endsAt").exists());
    }

    @Test
    void shouldReportOnlyTheMissingField() throws Exception {
        // given
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());

        // when / then
        mockMvc.perform(post("/api/bookings")
                        .header(HttpHeaders.AUTHORIZATION, userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roomId": %d, "startsAt": "%s"}
                                """.formatted(roomId, at(bookableDay(), "10:00"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.endsAt").exists())
                .andExpect(jsonPath("$.errors.roomId").doesNotExist())
                .andExpect(jsonPath("$.errors.startsAt").doesNotExist());
    }

    @Test
    void shouldRejectUnparseableTimestamp() throws Exception {
        // given
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());

        // when / then
        mockMvc.perform(post("/api/bookings")
                        .header(HttpHeaders.AUTHORIZATION, userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roomId": %d, "startsAt": "tomorrow at nine", "endsAt": "%s"}
                                """.formatted(roomId, at(bookableDay(), "10:00"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(MALFORMED_BODY));
    }

    @Test
    void shouldRejectLocalTimeWithoutZoneAndExplainTheFormat() throws Exception {
        // given
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());

        // when / then
        mockMvc.perform(post("/api/bookings")
                        .header(HttpHeaders.AUTHORIZATION, userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roomId": %d, "startsAt": "2030-11-02T09:00:00", "endsAt": "2030-11-02T10:00:00"}
                                """.formatted(roomId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(MALFORMED_BODY));
    }

    @Test
    void shouldRejectCreatingBookingWithoutToken() throws Exception {
        // given
        LocalDate day = bookableDay();

        // when / then
        mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(bookingJson(1L, at(day, "10:00"), at(day, "11:00"))))
                .andExpect(status().isUnauthorized());
    }

    // --- list my bookings ---

    @Test
    void shouldListOnlyTheCallersOwnBookings() throws Exception {
        // given
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String aliceToken = registerAndLogin(uniqueEmail());
        String bobToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        long aliceBooking = createBooking(aliceToken, roomId, at(day, "10:00"), at(day, "11:00"));
        long bobBooking = createBooking(bobToken, roomId, at(day, "12:00"), at(day, "13:00"));

        // when / then
        mockMvc.perform(get("/api/bookings/my").header(HttpHeaders.AUTHORIZATION, aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(aliceBooking))
                .andExpect(jsonPath("$.page.totalElements").value(1));

        mockMvc.perform(get("/api/bookings/my").header(HttpHeaders.AUTHORIZATION, bobToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].id").value(bobBooking))
                .andExpect(jsonPath("$.page.totalElements").value(1));
    }

    @Test
    void shouldReturnEmptyPageWhenUserHasNoBookings() throws Exception {
        // given
        String userToken = registerAndLogin(uniqueEmail());

        // when / then
        mockMvc.perform(get("/api/bookings/my").header(HttpHeaders.AUTHORIZATION, userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.page.totalElements").value(0));
    }

    @Test
    void shouldListOwnBookingsLatestStartFirstByDefault() throws Exception {
        // given: created in an order that differs from both id order and start order
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        long middle = createBooking(userToken, roomId, at(day.plusDays(1), "10:00"), at(day.plusDays(1), "11:00"));
        long earliest = createBooking(userToken, roomId, at(day, "10:00"), at(day, "11:00"));
        long latest = createBooking(userToken, roomId, at(day.plusDays(2), "10:00"), at(day.plusDays(2), "11:00"));

        // when / then
        mockMvc.perform(get("/api/bookings/my").header(HttpHeaders.AUTHORIZATION, userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(3))
                .andExpect(jsonPath("$.content[0].id").value(latest))
                .andExpect(jsonPath("$.content[1].id").value(middle))
                .andExpect(jsonPath("$.content[2].id").value(earliest));
    }

    @Test
    void shouldApplyRequestedSortAndPageSize() throws Exception {
        // given
        long roomId = createRoom(adminToken(), uniqueRoomName());
        String userToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        long middle = createBooking(userToken, roomId, at(day.plusDays(1), "10:00"), at(day.plusDays(1), "11:00"));
        long earliest = createBooking(userToken, roomId, at(day, "10:00"), at(day, "11:00"));
        createBooking(userToken, roomId, at(day.plusDays(2), "10:00"), at(day.plusDays(2), "11:00"));

        // when / then
        mockMvc.perform(get("/api/bookings/my")
                        .param("sort", "startsAt,asc")
                        .param("size", "2")
                        .header(HttpHeaders.AUTHORIZATION, userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].id").value(earliest))
                .andExpect(jsonPath("$.content[1].id").value(middle))
                .andExpect(jsonPath("$.page.size").value(2))
                .andExpect(jsonPath("$.page.totalElements").value(3))
                .andExpect(jsonPath("$.page.totalPages").value(2));
    }

    @Test
    void shouldRejectUnknownSortProperty() throws Exception {
        // given
        String userToken = registerAndLogin(uniqueEmail());

        // when / then
        mockMvc.perform(get("/api/bookings/my")
                        .param("sort", "doesNotExist")
                        .header(HttpHeaders.AUTHORIZATION, userToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Unknown sort property 'doesNotExist'"));
    }

    @Test
    void shouldNotAllowSortingByInternalEntityFields() throws Exception {
        // given
        String userToken = registerAndLogin(uniqueEmail());

        // when / then
        for (String internalField : new String[] {"user.passwordHash", "user", "room.id", "version"}) {
            mockMvc.perform(get("/api/bookings/my")
                            .param("sort", internalField)
                            .header(HttpHeaders.AUTHORIZATION, userToken))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value("Unknown sort property '%s'".formatted(internalField)));
        }
    }

    @Test
    void shouldSortByRoomName() throws Exception {
        // given
        String adminToken = adminToken();
        long roomB = createRoom(adminToken, "B " + UUID.randomUUID());
        long roomA = createRoom(adminToken, "A " + UUID.randomUUID());
        String userToken = registerAndLogin(uniqueEmail());
        LocalDate day = bookableDay();
        long bookingInB = createBooking(userToken, roomB, at(day, "10:00"), at(day, "11:00"));
        long bookingInA = createBooking(userToken, roomA, at(day, "10:00"), at(day, "11:00"));

        // when / then
        mockMvc.perform(get("/api/bookings/my")
                        .param("sort", "roomName,asc")
                        .header(HttpHeaders.AUTHORIZATION, userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(bookingInA))
                .andExpect(jsonPath("$.content[1].id").value(bookingInB));
    }

    @Test
    void shouldRejectListingBookingsWithoutToken() throws Exception {
        mockMvc.perform(get("/api/bookings/my"))
                .andExpect(status().isUnauthorized());
    }

    // --- helpers ---

    /** Books through the API, expects 201 and returns the new booking's id. */
    private long createBooking(String token, long roomId, Instant startsAt, Instant endsAt) throws Exception {
        String body = book(token, roomId, startsAt, endsAt)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }
}
