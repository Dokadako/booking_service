package com.dokadako.booking.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.dokadako.booking.AbstractIntegrationTest;

@ExtendWith(OutputCaptureExtension.class)
class DatabaseRoleIntegrationTest extends AbstractIntegrationTest {

    private static final String SUPERUSER_WARNING = "connected to the database as a superuser";

    @Test
    void shouldConnectAsTheApplicationsRoleWithoutSuperuserRights() {
        // when
        String role = jdbcClient.sql("select current_user").query(String.class).single();
        String superuser = jdbcClient.sql("select current_setting('is_superuser')").query(String.class).single();

        // then: the role docker/postgres-init creates, as with compose.yaml
        assertThat(role).as("current_user").isEqualTo("booking");
        assertThat(superuser).as("is_superuser").isEqualTo("off");
    }

    // --- DatabaseRoleCheck ---

    @Test
    void shouldNotWarnWhenConnectedAsTheApplicationsRole(CapturedOutput output) {
        // when
        runRoleCheckWith(jdbcClient);

        // then
        assertThat(output).doesNotContain(SUPERUSER_WARNING);
    }

    @Test
    void shouldWarnWhenConnectedAsASuperuser(CapturedOutput output) {
        // given: as with a database volume created by an older compose.yaml
        JdbcClient asSuperuser = JdbcClient.create(superuserDataSource());

        // when
        runRoleCheckWith(asSuperuser);

        // then
        assertThat(output).contains(SUPERUSER_WARNING);
    }

    /** Runs the check as the application does once it has started. */
    private static void runRoleCheckWith(JdbcClient jdbcClient) {
        new DatabaseRoleCheck(jdbcClient).run(new DefaultApplicationArguments());
    }
}
