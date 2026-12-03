package com.dokadako.booking.user;

import java.time.Clock;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates the administrator from ADMIN_EMAIL / ADMIN_PASSWORD (validated by {@link AdminProperties}), so no
 * credentials live in code or migrations. ADMIN_PASSWORD is the password the admin starts with; later it changes
 * with a password reset, or with ADMIN_PASSWORD_ROTATE=true and a NEW ADMIN_PASSWORD. Each value is applied once
 * (table applied_admin_passwords): overwriting on every start would undo a reset made because the old password
 * leaked, even if the flag were left switched on.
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
    private final ApplicationEventPublisher events;
    private final JdbcClient jdbcClient;
    private final Clock clock;

    AdminInitializer(AdminProperties properties, UserRepository userRepository, PasswordEncoder passwordEncoder,
                     TransactionTemplate transactionTemplate, ApplicationEventPublisher events,
                     JdbcClient jdbcClient, Clock clock) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.transactionTemplate = transactionTemplate;
        this.events = events;
        this.jdbcClient = jdbcClient;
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
            rememberApplied(properties.password());
            log.info("Created admin user {}", email);
            return;
        }
        User user = existing.get();
        if (user.getRole() != Role.ADMIN) {
            throw new IllegalStateException(
                    "ADMIN_EMAIL %s belongs to a regular user; choose another address".formatted(email));
        }
        if (passwordEncoder.matches(properties.password(), user.getPasswordHash())) {
            // Recorded here too: an admin created before V7 has a password nobody recorded as applied, and a
            // later reset would otherwise be undone by the rotate flag.
            if (!appliedBefore(properties.password())) {
                rememberApplied(properties.password());
            }
            return;
        }
        if (properties.rotatePassword() && !appliedBefore(properties.password())) {
            user.changePasswordHash(passwordEncoder.encode(properties.password()));
            rememberApplied(properties.password());
            events.publishEvent(new PasswordChanged(user.getId()));
            log.info("Changed the password of admin user {} (ADMIN_PASSWORD_ROTATE); unset that flag now", email);
        } else {
            log.info("Admin user {} has a password other than ADMIN_PASSWORD (changed by a reset?); keeping it. "
                    + "To replace it, set a new ADMIN_PASSWORD with ADMIN_PASSWORD_ROTATE=true.", email);
        }
    }

    private boolean appliedBefore(String password) {
        return jdbcClient.sql("select password_hash from applied_admin_passwords")
                .query(String.class)
                .list()
                .stream()
                .anyMatch(hash -> passwordEncoder.matches(password, hash));
    }

    private void rememberApplied(String password) {
        jdbcClient.sql("insert into applied_admin_passwords (password_hash, applied_at) values (:hash, :now)")
                .param("hash", passwordEncoder.encode(password))
                .param("now", Timestamp.from(Instant.now(clock)))
                .update();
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
