package com.dokadako.booking.user;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Creates the administrator from ADMIN_EMAIL / ADMIN_PASSWORD (validated by {@link AdminProperties}), so no
 * credentials live in code or migrations. ADMIN_PASSWORD is the password the admin starts with; later it changes
 * only with a password reset, or with ADMIN_PASSWORD_ROTATE=true for one restart. Overwriting it on every start
 * would undo a reset made because the old password leaked.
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
    private final Clock clock;

    AdminInitializer(AdminProperties properties, UserRepository userRepository, PasswordEncoder passwordEncoder,
                     TransactionTemplate transactionTemplate, ApplicationEventPublisher events, Clock clock) {
        this.properties = properties;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.transactionTemplate = transactionTemplate;
        this.events = events;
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
        if (passwordEncoder.matches(properties.password(), user.getPasswordHash())) {
            return;
        }
        if (properties.rotatePassword()) {
            user.changePasswordHash(passwordEncoder.encode(properties.password()));
            events.publishEvent(new PasswordChanged(user.getId()));
            log.info("Changed the password of admin user {} (ADMIN_PASSWORD_ROTATE); unset that flag now", email);
        } else {
            log.info("Admin user {} has a password other than ADMIN_PASSWORD (changed by a reset?); keeping it. "
                    + "Set ADMIN_PASSWORD_ROTATE=true for one restart to replace it.", email);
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
