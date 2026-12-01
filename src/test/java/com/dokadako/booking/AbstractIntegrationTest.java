package com.dokadako.booking;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.dokadako.booking.booking.BookingStatus;
import com.jayway.jsonpath.JsonPath;

/**
 * Base class for tests that run the whole application against a real PostgreSQL in Docker.
 * The container is started once and shared by all test classes, matching Spring's cached test context.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    protected static final String ADMIN_EMAIL = "admin@test.local";
    protected static final String ADMIN_PASSWORD = "admin-password";

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JdbcClient jdbcClient;

    // --- users and rooms ---

    protected String login(String email, String password) throws Exception {
        String body = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonPath.read(body, "$.accessToken");
    }

    protected String registerAndLogin(String email) throws Exception {
        String body = mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "password123"}
                                """.formatted(email)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonPath.read(body, "$.accessToken");
    }

    protected String adminToken() throws Exception {
        return login(ADMIN_EMAIL, ADMIN_PASSWORD);
    }

    /** Creates a room with capacity 8 and returns its id; the token must belong to an admin. */
    protected long createRoom(String token, String name) throws Exception {
        String body = mockMvc.perform(post("/api/rooms")
                        .header(HttpHeaders.AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(roomJson(name, 8)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    protected static String roomJson(String name, int capacity) {
        return """
                {"name": "%s", "capacity": %d, "description": "Test room"}
                """.formatted(name, capacity);
    }

    protected static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@test.local";
    }

    protected static String uniqueRoomName() {
        return "Room " + UUID.randomUUID();
    }

    // --- bookings ---

    /** Sends a booking request; the caller checks the response. */
    protected ResultActions book(String token, long roomId, Instant startsAt, Instant endsAt) throws Exception {
        return mockMvc.perform(post("/api/bookings")
                .header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(bookingJson(roomId, startsAt, endsAt)));
    }

    /** Books through the API, expects 201 and returns the new booking's id. */
    protected long createBooking(String token, long roomId, Instant startsAt, Instant endsAt) throws Exception {
        String body = book(token, roomId, startsAt, endsAt)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    /** Sends a cancel request; the caller checks the response. */
    protected ResultActions cancelBooking(String token, long bookingId) throws Exception {
        return mockMvc.perform(delete("/api/bookings/{id}", bookingId)
                .header(HttpHeaders.AUTHORIZATION, token));
    }

    /**
     * Writes a booking straight to the database and returns its id. For states the API cannot
     * create, such as a booking that has already started.
     */
    protected long insertBooking(String userEmail, long roomId, Instant startsAt, Instant endsAt,
                                 BookingStatus status) {
        return jdbcClient.sql("""
                        INSERT INTO bookings (room_id, user_id, starts_at, ends_at, status, created_at)
                        SELECT ?, id, ?, ?, ?, now() FROM users WHERE email = ?
                        RETURNING id""")
                .params(roomId, startsAt.atOffset(ZoneOffset.UTC), endsAt.atOffset(ZoneOffset.UTC),
                        status.name(), userEmail)
                .query(Long.class)
                .single();
    }

    protected static String bookingJson(long roomId, Instant startsAt, Instant endsAt) {
        return """
                {"roomId": %d, "startsAt": "%s", "endsAt": "%s"}
                """.formatted(roomId, startsAt, endsAt);
    }

    /** Counts the room's bookings in the database itself, so the check does not depend on what the API reports. */
    protected long bookingsStoredIn(long roomId) {
        return jdbcClient.sql("SELECT COUNT(*) FROM bookings WHERE room_id = ?")
                .param(roomId)
                .query(Long.class)
                .single();
    }

    // --- time ---

    /**
     * The day after tomorrow in UTC: every time of that day is at least 24 hours ahead and well
     * within the 90-day horizon. Call it once per test so all times share the same day.
     */
    protected static LocalDate bookableDay() {
        return LocalDate.now(ZoneOffset.UTC).plusDays(2);
    }

    /** Yesterday in UTC: every time of that day is in the past. */
    protected static LocalDate pastDay() {
        return LocalDate.now(ZoneOffset.UTC).minusDays(1);
    }

    /** A wall-clock time such as "10:00" on the given day, in UTC. */
    protected static Instant at(LocalDate day, String time) {
        return day.atTime(LocalTime.parse(time)).toInstant(ZoneOffset.UTC);
    }
}
