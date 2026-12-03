package com.dokadako.booking;

import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import com.dokadako.booking.booking.BookingStatus;
import com.jayway.jsonpath.JsonPath;

/**
 * Base class for tests that run the whole application against a real PostgreSQL in Docker, set up as compose.yaml
 * sets it up: the application connects as a role that owns its database but is not a superuser, so every test also
 * shows that the application needs no more. Emails go to Mailpit, also in Docker, as with compose.yaml. The
 * containers are started once and shared by all test classes, matching Spring's cached test context.
 *
 * <h2>Client IPs</h2>
 * Failed logins are counted per client IP, and 5 block it (LoginThrottle); password reset requests and emails are
 * limited per IP too. MockMvc sends every request from {@value #MOCK_MVC_CLIENT_IP}, so:
 * <ul>
 *   <li>Tests that count failed logins, block an IP or request password resets send those requests from an IP of
 *       their own: {@link #uniqueClientIp()} with {@link #fromIp(String)} or {@link #postLoginFrom}. What they
 *       count is then only their own, whatever ran before, and they leave other tests alone.</li>
 *   <li>Other tests keep MockMvc's IP, and a wrong password or two in them is fine: before every test,
 *       {@link #forgetFailedLoginsFromMockMvcsIp()} resets its count, so failures can never add up across tests
 *       until they block the logins of all tests that follow.</li>
 * </ul>
 *
 * <h2>Background work</h2>
 * Some work runs after the response, on the application's task executor (e.g. a password reset request and its
 * email). Wait for a result that must appear with Awaitility; to check that something did <em>not</em> happen,
 * first wait until all background work has finished ({@link #awaitBackgroundTasksFinished()}), or the check could
 * pass only because the work has not run yet.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(BackgroundTasks.class)
public abstract class AbstractIntegrationTest {

    protected static final String ADMIN_EMAIL = "admin@test.local";
    protected static final String ADMIN_PASSWORD = "admin-password";

    /** The password {@link #registerAndLogin} and {@link #registerNewUser} register with. */
    protected static final String REGISTERED_PASSWORD = "password123";

    /** Where MockMvc sends every request from, unless a test chooses another IP with {@link #fromIp}. */
    protected static final String MOCK_MVC_CLIENT_IP = "127.0.0.1";

    /** Numbers the IPs handed out: the database is new in every test run, so no IP has a history. */
    private static final AtomicInteger IPS_HANDED_OUT = new AtomicInteger();

    /** lock_timeout is 2 s in application-test.yml: a request must be seen waiting well before it gives up. */
    private static final Duration SEEN_WAITING_WITHIN = Duration.ofSeconds(1);

    /**
     * The image compose.yaml runs, postgres:17-alpine pinned to the same digest. Testcontainers accepts a digest
     * only without the tag. Dependabot updates only compose.yaml: copy its new digest here in the same change.
     */
    private static final String POSTGRES_IMAGE =
            "postgres@sha256:f9cf3e1f0066f0eb0c48707d864f0ac5941e9ff454a072077d97a4d278d07d73";

    /** The role, and its database, that docker/postgres-init creates and the application connects as. */
    private static final String APP_ROLE = "booking";
    private static final String APP_DB_PASSWORD = "test-only-app-password";

    /** Runs compose's init scripts on first start; the container's own superuser is used only by them. */
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(POSTGRES_IMAGE)
            .withEnv("APP_DB_PASSWORD", APP_DB_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath("docker/postgres-init"), "/docker-entrypoint-initdb.d");

    /**
     * The image compose.yaml runs, axllent/mailpit:v1.34.1 pinned to the same digest, again without the tag.
     * Copy a new digest from compose.yaml here in the same change, as for PostgreSQL.
     */
    private static final String MAILPIT_IMAGE =
            "axllent/mailpit@sha256:1c0beb8db617aa61841cfcbb166529a6c246f606059038e3b0bf08d609fbfb3d";

    /**
     * Catches every email the application sends. Tests read the emails to an email address with
     * {@code MAILPIT.emailsTo(email)}; every test registers emails of its own ({@link #uniqueEmail()}), so it sees
     * only its own emails, even while emails of an earlier test are still arriving. So the mailbox is never emptied.
     */
    protected static final MailpitContainer MAILPIT = new MailpitContainer(MAILPIT_IMAGE);

    static {
        POSTGRES.start();
        MAILPIT.start();
    }

    @DynamicPropertySource
    static void connectAsTheApplicationsRole(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:postgresql://%s:%d/%s".formatted(
                POSTGRES.getHost(), POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT), APP_ROLE));
        registry.add("spring.datasource.username", () -> APP_ROLE);
        registry.add("spring.datasource.password", () -> APP_DB_PASSWORD);
    }

    @DynamicPropertySource
    static void sendEmailsToMailpit(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", MAILPIT::getHost);
        registry.add("spring.mail.port", MAILPIT::getSmtpPort);
    }

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JdbcClient jdbcClient;

    @Autowired
    private DataSource dataSource;

    @Autowired
    protected BackgroundTasks backgroundTasks;

    /** Runs the requests of {@link #sendInBackground}; a new one for every test. */
    private final ExecutorService background = Executors.newCachedThreadPool();

    /** See "Client IPs" above: every test starts with no failed logins counted for MockMvc's IP. */
    @BeforeEach
    void forgetFailedLoginsFromMockMvcsIp() {
        jdbcClient.sql("DELETE FROM failed_logins WHERE ip = ?").param(MOCK_MVC_CLIENT_IP).update();
    }

    @AfterEach
    void stopBackgroundRequests() {
        background.shutdownNow();
    }

    /** Waits until the application has finished all its background work, see "Background work" above. */
    protected void awaitBackgroundTasksFinished() {
        backgroundTasks.awaitAllFinished();
    }

    // --- client IPs ---

    /** An IPv4 address no other request of this test run has come from: 10.0.0.1, 10.0.0.2, ... */
    protected static String uniqueClientIp() {
        int n = IPS_HANDED_OUT.incrementAndGet();
        return "10.%d.%d.%d".formatted((n >> 16) & 0xFF, (n >> 8) & 0xFF, n & 0xFF);
    }

    /**
     * The first four groups of an IPv6 /64 network no other request of this test run has come from, such as
     * "2001:db8:0:7" (2001:db8::/32 is reserved for documentation). Append the rest, e.g. {@code network + "::1"}.
     */
    protected static String uniqueIpv6Network() {
        int n = IPS_HANDED_OUT.incrementAndGet();
        return "2001:db8:%x:%x".formatted((n >> 16) & 0xFFFF, n & 0xFFFF);
    }

    /**
     * Sends a MockMvc request from this client IP instead of {@value #MOCK_MVC_CLIENT_IP}, as a request from another
     * machine would arrive, e.g. {@code post("/api/auth/password-reset").with(fromIp(clientIp))}.
     */
    protected static RequestPostProcessor fromIp(String clientIp) {
        return request -> {
            request.setRemoteAddr(clientIp);
            return request;
        };
    }

    // --- users and rooms ---

    /** Sends a login request from MockMvc's IP; the caller checks the response. */
    protected ResultActions postLogin(String email, String password) throws Exception {
        return postLoginFrom(MOCK_MVC_CLIENT_IP, email, password);
    }

    /** Sends a login request from the given client IP; the caller checks the response. */
    protected ResultActions postLoginFrom(String clientIp, String email, String password) throws Exception {
        return mockMvc.perform(post("/api/auth/login")
                .with(fromIp(clientIp))
                .contentType(MediaType.APPLICATION_JSON)
                .content(credentialsJson(email, password)));
    }

    /** Sends this many logins with a wrong password from the IP, and expects each to be answered 401. */
    protected void failLoginsFrom(String clientIp, String email, int times) throws Exception {
        for (int i = 0; i < times; i++) {
            postLoginFrom(clientIp, email, "wrong-password")
                    .andExpect(status().isUnauthorized());
        }
    }

    /** Logs in, expects 200 and returns the "Bearer ..." value for the Authorization header. */
    protected String login(String email, String password) throws Exception {
        String body = postLogin(email, password)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonPath.read(body, "$.accessToken");
    }

    /** Sends a registration request; the caller checks the response. */
    protected ResultActions postRegistration(String email, String password) throws Exception {
        return mockMvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(credentialsJson(email, password)));
    }

    /** Registers with {@link #REGISTERED_PASSWORD}, expects 201 and returns the "Bearer ..." value. */
    protected String registerAndLogin(String email) throws Exception {
        String body = postRegistration(email, REGISTERED_PASSWORD)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return "Bearer " + JsonPath.read(body, "$.accessToken");
    }

    /** Registers a user with a new email and {@link #REGISTERED_PASSWORD}; returns the email. */
    protected String registerNewUser() throws Exception {
        String email = uniqueEmail();
        registerAndLogin(email);
        return email;
    }

    private static String credentialsJson(String email, String password) {
        return """
                {"email": "%s", "password": "%s"}
                """.formatted(email, password);
    }

    protected String adminToken() throws Exception {
        return login(ADMIN_EMAIL, ADMIN_PASSWORD);
    }

    /** Sends a request to create a room with capacity 8; the caller checks the response. */
    protected ResultActions postRoom(String token, String name) throws Exception {
        return mockMvc.perform(post("/api/rooms")
                .header(HttpHeaders.AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(roomJson(name, 8)));
    }

    /** Creates a room with capacity 8 and returns its id; the token must belong to an admin. */
    protected long createRoom(String token, String name) throws Exception {
        String body = postRoom(token, name)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return idIn(body);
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
        return idIn(body);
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

    /** Writes a confirmed booking that started an hour ago and ends in an hour; returns its id. */
    protected long insertBookingInProgress(String userEmail, long roomId) {
        Instant now = Instant.now();
        return insertBooking(userEmail, roomId,
                now.minus(Duration.ofHours(1)), now.plus(Duration.ofHours(1)), BookingStatus.CONFIRMED);
    }

    /** Writes a confirmed booking for yesterday 10:00-11:00; returns its id. */
    protected long insertPastBooking(String userEmail, long roomId) {
        return insertBooking(userEmail, roomId,
                at(pastDay(), "10:00"), at(pastDay(), "11:00"), BookingStatus.CONFIRMED);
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

    /** Connections as the container's superuser, the one the init scripts run as; never the application's. */
    protected static DataSource superuserDataSource() {
        return new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    // --- reading responses ---

    /** The "id" of a JSON body. */
    protected static long idIn(String json) {
        return ((Number) JsonPath.read(json, "$.id")).longValue();
    }

    /** The numbers a JSON path selects, such as "$.content[*].id", as longs. */
    protected static List<Long> idsAt(String json, String jsonPath) {
        List<Number> numbers = JsonPath.read(json, jsonPath);
        return numbers.stream().map(Number::longValue).toList();
    }

    // --- concurrent requests ---

    /** A request to send from another thread, such as {@code () -> cancelBooking(token, bookingId)}. */
    @FunctionalInterface
    protected interface Request {
        ResultActions send() throws Exception;
    }

    /**
     * How a request ended: its status, such as "409 CONFLICT", and its body. If the app did not handle
     * an exception, the status names it instead, such as "threw IllegalStateException", and the body is empty.
     */
    protected record Outcome(String status, String body) {

        /** The message of a problem-detail body. */
        public String detail() {
            return JsonPath.read(body, "$.detail");
        }

        /** The id in the body of a 201. */
        public long id() {
            return idIn(body);
        }
    }

    /** How the two requests of {@link #sendBothBehind} ended, in the order they were sent. */
    protected record Outcomes(Outcome first, Outcome second) {

        public List<String> statuses() {
            return List.of(first.status(), second.status());
        }
    }

    protected static Outcome outcomeOf(Request request) {
        try {
            MockHttpServletResponse response = request.send().andReturn().getResponse();
            return new Outcome(HttpStatus.valueOf(response.getStatus()).toString(), response.getContentAsString());
        } catch (Exception ex) {
            // MockMvc rethrows an exception the app did not handle, wrapped in a ServletException
            Throwable unhandled = ex.getCause() != null ? ex.getCause() : ex;
            return new Outcome("threw " + unhandled.getClass().getSimpleName(), "");
        }
    }

    protected Future<Outcome> sendInBackground(Request request) {
        return background.submit(() -> outcomeOf(request));
    }

    /**
     * Sends two requests that need a lock the open transaction holds: the first, and once it waits for
     * the lock, the second. Once both wait, ends the transaction and returns how each request ended.
     * PostgreSQL grants a row lock to its waiters in the order they arrived, so with a row lock the first
     * request runs to its end before the second continues.
     */
    protected Outcomes sendBothBehind(OpenTransaction lockHolder, Request first, Request second) throws Exception {
        Future<Outcome> firstOutcome;
        Future<Outcome> secondOutcome;
        try (lockHolder) {
            firstOutcome = sendInBackground(first);
            awaitConnectionsWaitingForALock("the first request waits for the lock", 1);
            secondOutcome = sendInBackground(second);
            awaitConnectionsWaitingForALock("the second request waits for the lock too", 2);
        }
        return new Outcomes(firstOutcome.get(10, TimeUnit.SECONDS), secondOutcome.get(10, TimeUnit.SECONDS));
    }

    /** Holds the room's row lock, the one that booking, editing and deactivating the room take. */
    protected OpenTransaction lockRoomInOpenTransaction(long roomId) throws SQLException {
        return runInOpenTransaction("SELECT id FROM rooms WHERE id = ? FOR NO KEY UPDATE", roomId);
    }

    /** Holds the booking's row lock, the one that cancelling it takes. Reading the booking is not blocked. */
    protected OpenTransaction lockBookingInOpenTransaction(long bookingId) throws SQLException {
        return runInOpenTransaction("SELECT id FROM bookings WHERE id = ? FOR NO KEY UPDATE", bookingId);
    }

    /**
     * Runs the statement on a connection of its own, as a concurrent request would, and keeps that
     * transaction open, with the locks it took, until the returned transaction is closed.
     */
    protected OpenTransaction runInOpenTransaction(String sql, Object... params) throws SQLException {
        Connection connection = dataSource.getConnection();
        try {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int i = 0; i < params.length; i++) {
                    statement.setObject(i + 1, params[i]);
                }
                statement.execute();
            }
            return new OpenTransaction(connection);
        } catch (SQLException ex) {
            connection.close();
            throw ex;
        }
    }

    /** Closing it rolls the transaction back, which releases its locks. */
    protected record OpenTransaction(Connection connection) implements AutoCloseable {

        @Override
        public void close() throws SQLException {
            connection.rollback();
            connection.close();
        }
    }

    /** Waits until this many connections of the application wait for a lock, e.g. one an OpenTransaction holds. */
    protected void awaitConnectionsWaitingForALock(String alias, int count) {
        await(alias).atMost(SEEN_WAITING_WITHIN).until(() -> connectionsWaitingForALock() == count);
    }

    /** Connections of the application to the test database whose current statement waits for a lock. */
    private long connectionsWaitingForALock() {
        return jdbcClient.sql("""
                        SELECT COUNT(*) FROM pg_stat_activity
                        WHERE datname = current_database()
                          AND backend_type = 'client backend'
                          AND wait_event_type = 'Lock'""")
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
