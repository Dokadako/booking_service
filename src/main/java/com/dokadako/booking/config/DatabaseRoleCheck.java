package com.dokadako.booking.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Warns when the application connects to PostgreSQL as a superuser, for example with a database volume created
 * by an older compose.yaml. A superuser can run shell commands on the database server
 * ({@code COPY ... FROM PROGRAM}), so a bug that lets someone run SQL would give them much more.
 */
@Component
class DatabaseRoleCheck implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DatabaseRoleCheck.class);

    private final JdbcClient jdbcClient;

    DatabaseRoleCheck(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public void run(ApplicationArguments args) {
        String superuser = jdbcClient.sql("select current_setting('is_superuser')").query(String.class).single();
        if ("on".equals(superuser)) {
            log.warn("The application is connected to the database as a superuser. Use a role without superuser "
                    + "rights; with docker compose, recreate the volume: docker compose down -v (deletes local data).");
        }
    }
}
