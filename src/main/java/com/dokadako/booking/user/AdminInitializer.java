package com.dokadako.booking.user;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * Creates or updates the administrator from ADMIN_EMAIL / ADMIN_PASSWORD, so no credentials live in code or
 * migrations. Changing ADMIN_PASSWORD and restarting changes the admin's password.
 * <p>
 * Runs once all beans exist but before the web server accepts requests, so nobody can register the admin's
 * email as a regular user first.
 */
@Component
class AdminInitializer implements SmartInitializingSingleton {

    static final int MIN_PASSWORD_LENGTH = 12;

    /** BCrypt refuses longer passwords; checked here so the error names ADMIN_PASSWORD. */
    static final int MAX_PASSWORD_BYTES = 72;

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
        if (!StringUtils.hasText(properties.email()) || !StringUtils.hasText(properties.password())) {
            log.info("ADMIN_EMAIL / ADMIN_PASSWORD not set, skipping admin creation");
            return;
        }
        if (properties.password().length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalStateException("ADMIN_PASSWORD must be at least %d characters"
                    .formatted(MIN_PASSWORD_LENGTH));
        }
        if (properties.password().getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new IllegalStateException("ADMIN_PASSWORD must be at most %d bytes".formatted(MAX_PASSWORD_BYTES));
        }
        String email = Emails.normalize(properties.email());
        transactionTemplate.executeWithoutResult(status -> createOrUpdateAdmin(email));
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
}
