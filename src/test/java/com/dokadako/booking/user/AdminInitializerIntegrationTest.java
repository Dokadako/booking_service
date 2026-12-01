package com.dokadako.booking.user;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import com.dokadako.booking.AbstractIntegrationTest;

/**
 * The admin of the test profile (admin@test.local) is created at startup; every test that calls adminToken() logs
 * in as it. This test runs the initializer again, as a restart with other settings would, for another email.
 */
class AdminInitializerIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private Clock clock;

    @Test
    void shouldLetTheAdminLogInWithTheNewPasswordOnlyAfterAdminPasswordChanged() throws Exception {
        // given: an admin created at an earlier start
        String email = uniqueEmail();
        restartWith(email, "first-admin-password");

        // when
        restartWith(email, "second-admin-password");

        // then: the new hash was written to the database, not only to the entity
        login(email, "second-admin-password");
        postLogin(email, "first-admin-password")
                .andExpect(status().isUnauthorized());
    }

    /** Runs the initializer as a start of the application with these ADMIN_EMAIL and ADMIN_PASSWORD would. */
    private void restartWith(String email, String password) {
        new AdminInitializer(new AdminProperties(email, password), userRepository, passwordEncoder,
                transactionTemplate, clock)
                .afterSingletonsInstantiated();
    }
}
