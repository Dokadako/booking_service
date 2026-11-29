package com.dokadako.booking.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import com.dokadako.booking.AbstractIntegrationTest;

class BookingOverlapIntegrationTest extends AbstractIntegrationTest {

    private static final int THREADS = 10;

    @Test
    void shouldCreateExactlyOneBookingWhenTenUsersBookTheSameSlotAtOnce() throws Exception {
        // given: ten users, each with their own token, all aiming at the same room and hour
        long roomId = createRoom(adminToken(), "Room " + UUID.randomUUID());
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            tokens.add(registerAndLogin("user-" + UUID.randomUUID() + "@test.local"));
        }
        Instant startsAt = Instant.now().truncatedTo(ChronoUnit.HOURS).plus(Duration.ofDays(1));
        String body = bookingJson(roomId, startsAt, startsAt.plus(Duration.ofHours(1)));

        // when: all requests are released at the same moment
        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> responses = new ArrayList<>();
        for (String token : tokens) {
            responses.add(executor.submit(() -> {
                ready.countDown();
                go.await();
                return mockMvc.perform(post("/api/bookings")
                                .header(HttpHeaders.AUTHORIZATION, token)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                        .andReturn().getResponse().getStatus();
            }));
        }
        ready.await();
        go.countDown();
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> response : responses) {
            statuses.add(response.get(30, TimeUnit.SECONDS));
        }
        executor.shutdown();

        // then: one winner, everyone else told the slot is taken
        assertThat(statuses).filteredOn(s -> s == HttpStatus.CREATED.value()).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == HttpStatus.CONFLICT.value()).hasSize(THREADS - 1);
    }

    @Test
    void shouldRejectOverlappingBookingOfSameRoom() throws Exception {
        // given: 10:00-11:00 is booked
        long roomId = createRoom(adminToken(), "Room " + UUID.randomUUID());
        String user = registerAndLogin("user-" + UUID.randomUUID() + "@test.local");
        Instant ten = Instant.now().truncatedTo(ChronoUnit.HOURS).plus(Duration.ofDays(1));
        book(user, roomId, ten, ten.plus(Duration.ofHours(1)))
                .andExpect(status().isCreated());

        // when / then: 10:30-11:30 overlaps it
        book(user, roomId, ten.plus(Duration.ofMinutes(30)), ten.plus(Duration.ofMinutes(90)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Room is already booked for this time"));
    }

    private org.springframework.test.web.servlet.ResultActions book(String token, long roomId,
                                                                     Instant startsAt, Instant endsAt)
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
