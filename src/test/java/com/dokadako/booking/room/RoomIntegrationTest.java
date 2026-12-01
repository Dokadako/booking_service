package com.dokadako.booking.room;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.SQLException;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

import com.dokadako.booking.AbstractIntegrationTest;

class RoomIntegrationTest extends AbstractIntegrationTest {

    private static final String CREATED = HttpStatus.CREATED.toString();
    private static final String CONFLICT = HttpStatus.CONFLICT.toString();

    @Test
    void adminShouldCreateUpdateAndDeleteRoom() throws Exception {
        String admin = adminToken();
        long id = createRoom(admin, uniqueRoomName());

        String newName = uniqueRoomName();
        mockMvc.perform(put("/api/rooms/{id}", id)
                        .header(HttpHeaders.AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(roomJson(newName, 12)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(newName))
                .andExpect(jsonPath("$.capacity").value(12));

        mockMvc.perform(delete("/api/rooms/{id}", id).header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/rooms/{id}", id).header(HttpHeaders.AUTHORIZATION, admin))
                .andExpect(status().isNotFound());
    }

    @Test
    void userShouldReadRoomsButNotModifyThem() throws Exception {
        long id = createRoom(adminToken(), uniqueRoomName());
        String user = registerAndLogin(uniqueEmail());

        mockMvc.perform(get("/api/rooms/{id}", id).header(HttpHeaders.AUTHORIZATION, user))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/rooms").header(HttpHeaders.AUTHORIZATION, user))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray());

        mockMvc.perform(post("/api/rooms")
                        .header(HttpHeaders.AUTHORIZATION, user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(roomJson(uniqueRoomName(), 5)))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/rooms/{id}", id).header(HttpHeaders.AUTHORIZATION, user))
                .andExpect(status().isForbidden());
    }

    @Test
    void shouldRejectDuplicateRoomNameIgnoringCase() throws Exception {
        String admin = adminToken();
        String name = uniqueRoomName();
        createRoom(admin, name);

        mockMvc.perform(post("/api/rooms")
                        .header(HttpHeaders.AUTHORIZATION, admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(roomJson(name.toUpperCase(), 5)))
                .andExpect(status().isConflict());
    }

    @Test
    void shouldAnswerConflictToOneOfTwoAdminsCreatingTheSameNameAtOnce() throws Exception {
        // given
        String adminToken = adminToken();
        String name = uniqueRoomName();
        Request create = () -> postRoom(adminToken, name);

        // when: both creates pass the name check, then wait to insert while the rooms table is locked
        Outcomes outcomes = sendBothBehind(lockRoomsTableAgainstWrites(), create, create);

        // then: the unique index stops one insert, answered like the check would: 409, not 500
        assertThat(outcomes.statuses()).containsExactlyInAnyOrder(CREATED, CONFLICT);
        Outcome refused = CONFLICT.equals(outcomes.first().status()) ? outcomes.first() : outcomes.second();
        assertThat(refused.detail()).isEqualTo("Room with name '%s' already exists".formatted(name));
    }

    @Test
    void shouldRejectInvalidRoom() throws Exception {
        mockMvc.perform(post("/api/rooms")
                        .header(HttpHeaders.AUTHORIZATION, adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(roomJson("", 0)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.name").exists())
                .andExpect(jsonPath("$.errors.capacity").exists());
    }

    @Test
    void shouldReturnNotFoundForUnknownRoom() throws Exception {
        mockMvc.perform(get("/api/rooms/{id}", Long.MAX_VALUE).header(HttpHeaders.AUTHORIZATION, adminToken()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Room %d not found".formatted(Long.MAX_VALUE)));
    }

    @Test
    void shouldRejectUnknownSortProperty() throws Exception {
        mockMvc.perform(get("/api/rooms")
                        .param("sort", "doesNotExist")
                        .header(HttpHeaders.AUTHORIZATION, adminToken()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Unknown sort property 'doesNotExist'"));
    }

    @Test
    void shouldRejectPageNumberWhoseOffsetDoesNotFitInAnInt() throws Exception {
        // page × default size 20 is far beyond Integer.MAX_VALUE, which the query's offset cannot hold
        mockMvc.perform(get("/api/rooms")
                        .param("page", String.valueOf(Integer.MAX_VALUE))
                        .header(HttpHeaders.AUTHORIZATION, adminToken()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Page number is too large"));
    }

    // --- helpers ---

    /** Lets other transactions read the rooms table but not write to it, until the transaction is closed. */
    private OpenTransaction lockRoomsTableAgainstWrites() throws SQLException {
        return runInOpenTransaction("LOCK TABLE rooms IN SHARE MODE");
    }
}
