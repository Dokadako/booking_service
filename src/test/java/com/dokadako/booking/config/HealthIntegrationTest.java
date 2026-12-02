package com.dokadako.booking.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.HealthContributors;
import org.springframework.boot.health.registry.HealthContributorRegistry;

import com.dokadako.booking.AbstractIntegrationTest;

/**
 * A mail outage must not mark the service as down (and get it restarted): only reset emails wait. The tests share
 * Mailpit, which is always reachable, so instead of stopping it this shows that health never asks the mail server.
 */
class HealthIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private HealthContributorRegistry healthContributors;

    @Test
    void shouldNotAskTheMailServerForTheServicesHealth() {
        // then: management.health.mail.enabled is false in application.yml; Spring Boot would otherwise add "mail"
        assertThat(healthContributors.stream().map(HealthContributors.Entry::name))
                .as("health contributors")
                .isNotEmpty()
                .doesNotContain("mail");
    }

    @Test
    void shouldReportUpToAnyoneAsking() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }
}
