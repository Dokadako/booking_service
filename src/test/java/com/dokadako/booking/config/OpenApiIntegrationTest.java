package com.dokadako.booking.config;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;

import com.dokadako.booking.AbstractIntegrationTest;

class OpenApiIntegrationTest extends AbstractIntegrationTest {

    @Test
    void shouldDocumentAuthEndpointsAsPublicAndOthersAsProtected() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/auth/login'].post.security").value(empty()))
                .andExpect(jsonPath("$.paths['/api/auth/register'].post.security").value(empty()))
                .andExpect(jsonPath("$.paths['/api/auth/password-reset'].post.security").value(empty()))
                .andExpect(jsonPath("$.paths['/api/auth/password-reset/confirm'].post.security").value(empty()))
                .andExpect(jsonPath("$.security").value(not(empty())));
    }

    @Test
    void shouldNotDocumentTheCallersTokenAsARequestParameter() throws Exception {
        // the bookings endpoints take the caller's JwtAuthenticationToken, which comes from the Authorization
        // header, so clients must not be asked for it as a parameter
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/bookings'].post.parameters").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/bookings/my'].get.parameters[*].name").value(not(hasItem("token"))))
                .andExpect(jsonPath("$.paths['/api/bookings/{id}'].delete.parameters[*].name").value(contains("id")))
                .andExpect(jsonPath("$.components.schemas.JwtAuthenticationToken").doesNotExist());
    }
}
