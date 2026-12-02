package com.dokadako.booking.user;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates or updates the administrator from ADMIN_EMAIL / ADMIN_PASSWORD (validated by {@link AdminProperties}),
 * so no credentials live in code or migrations. Changing ADMIN_PASSWORD and restarting changes the password.
 * <p>
 * Runs when all beans exist. Spring Boot opens Tomcat's port only after that, when the context starts, so nobody
 * can register the admin's email as a regular user first.
 */
@Component
class AdminInitializer implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(AdminInitializer.class);

    private final AdminProperties properties;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    AdminInitializer(AdminProperties properties, UserRepository userRepository, PasswordEncoder passwordEncoder,
                     TransactionTemplate transactionTemplate, Clock clock) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.transactionTemplate = transactionTemplate;
        this.clock = clock;
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!properties.isSet()) {
            log.info("ADMIN_EMAIL / ADMIN_PASSWORD not set, skipping admin creation");
            return;
        }
        String email = Emails.normalize(properties.email());
        // One transaction for the lookup and the insert or password change.
        transactionTemplate.executeWithoutResult(status -> createOrUpdateAdmin(email));
        warnAboutOtherAdmins(email);
    }

    private void createOrUpdateAdmin(String email) {
        Optional<User> existing = userRepository.findByEmail(email);
        if (existing.isEmpty()) {
            userRepository.save(new User(email, passwordEncoder.encode(properties.password()),
                    Role.ADMIN, Instant.now(clock)));
            log.info("Created admin user {}", email);
            return;
        }
        User user = existing.get();
        if (user.getRole() != Role.ADMIN) {
            throw new IllegalStateException(
                    "ADMIN_EMAIL %s belongs to a regular user; choose another address".formatted(email));
        }
        if (!passwordEncoder.matches(properties.password(), user.getPasswordHash())) {
            user.changePasswordHash(passwordEncoder.encode(properties.password()));
            log.info("Changed the password of admin user {}", email);
        }
    }

    /** Changing ADMIN_EMAIL creates a new admin but leaves the old one an admin; say so on every start. */
    private void warnAboutOtherAdmins(String email) {
        List<String> others = userRepository.findEmailsByRole(Role.ADMIN).stream()
                .filter(other -> !other.equals(email))
                .toList();
        if (!others.isEmpty()) {
            log.warn("Other admin accounts exist besides ADMIN_EMAIL: {}. Demote them in the database "
                    + "if they should no longer be admins.", others);
        }
    }
}
