package com.dokadako.booking.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Async;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.dokadako.booking.common.BadRequestException;
import com.dokadako.booking.user.Emails;
import com.dokadako.booking.user.User;
import com.dokadako.booking.user.UserRepository;

/**
 * Password reset by an emailed one-time link. Completing a reset also lifts the login block of the address the
 * reset was requested from (see {@link LoginThrottle}).
 */
@Service
class PasswordResetService {

    static final String INVALID_LINK = "This link is invalid or has expired; request a new one";

    /** Caps on reset emails in the last hour, so the form cannot be used to flood someone's inbox. */
    static final int MAX_EMAILS_PER_ACCOUNT_PER_HOUR = 3;
    static final int MAX_EMAILS_PER_ADDRESS_PER_HOUR = 10;

    private static final SecureRandom RANDOM = new SecureRandom();

    /** Keys of the PostgreSQL advisory locks taken in {@link #request}: one namespace per kind of key. */
    private static final int ADDRESS_LOCK = 1;
    private static final int ACCOUNT_LOCK = 2;

    private final UserRepository userRepository;
    private final PasswordResetTokenRepository tokenRepository;
    private final LoginThrottle loginThrottle;
    private final PasswordEncoder passwordEncoder;
    private final ApplicationEventPublisher events;
    private final PasswordResetProperties properties;
    private final JdbcClient jdbcClient;
    private final Clock clock;

    PasswordResetService(UserRepository userRepository, PasswordResetTokenRepository tokenRepository,
                         LoginThrottle loginThrottle, PasswordEncoder passwordEncoder,
                         ApplicationEventPublisher events, PasswordResetProperties properties,
                         JdbcClient jdbcClient, Clock clock) {
        this.userRepository = userRepository;
        this.tokenRepository = tokenRepository;
        this.loginThrottle = loginThrottle;
        this.passwordEncoder = passwordEncoder;
        this.events = events;
        this.properties = properties;
        this.jdbcClient = jdbcClient;
        this.clock = clock;
    }

    /**
     * Creates a link and has it emailed, if the email is registered and the hourly caps allow.
     * <p>
     * Runs in the background ({@code @Async}): the caller answers at once, the same way in every case, so neither
     * the answer nor its timing reveals whether the email is registered (a registered one costs database writes).
     */
    @Async
    @Transactional
    public void request(String email, String clientIp) {
        Optional<User> user = userRepository.findByEmail(Emails.normalize(email));
        if (user.isEmpty()) {
            return;
        }
        // Requests from the same address or for the same account wait here one after another, held until the
        // transaction ends; without this, parallel requests all counted below the cap and all sent an email.
        // The address is always locked first, so two requests can never wait for each other.
        lock(ADDRESS_LOCK, clientIp);
        lock(ACCOUNT_LOCK, user.get().getId().toString());
        if (tooManyRecentEmails(user.get(), clientIp)) {
            return;
        }
        String token = newToken();
        Instant now = Instant.now(clock);
        tokenRepository.save(new PasswordResetToken(user.get(), sha256(token), clientIp, now,
                now.plus(properties.ttl())));
        events.publishEvent(new PasswordResetRequested(user.get().getId(), user.get().getEmail(), token));
    }

    @Transactional
    void confirm(String token, String newPassword) {
        Instant now = Instant.now(clock);
        PasswordResetToken resetToken = tokenRepository.findUsableForUpdate(sha256(token), now)
                .orElseThrow(() -> new BadRequestException(INVALID_LINK));
        User user = resetToken.getUser();
        user.changePasswordHash(passwordEncoder.encode(newPassword));
        tokenRepository.useUpAllOpenLinks(user.getId(), now);
        loginThrottle.clearFailures(resetToken.getRequestedFromIp());
    }

    /** A transaction-scoped PostgreSQL advisory lock: a lock on a value rather than on a row. */
    private void lock(int namespace, String key) {
        jdbcClient.sql("select pg_advisory_xact_lock(:namespace, hashtext(:key))")
                .param("namespace", namespace)
                .param("key", key)
                .query()
                .singleRow();
    }

    private boolean tooManyRecentEmails(User user, String clientIp) {
        Instant hourAgo = Instant.now(clock).minus(Duration.ofHours(1));
        return tokenRepository.countByUserIdAndCreatedAtAfter(user.getId(), hourAgo)
                >= MAX_EMAILS_PER_ACCOUNT_PER_HOUR
                || tokenRepository.countByRequestedFromIpAndCreatedAtAfter(clientIp, hourAgo)
                >= MAX_EMAILS_PER_ADDRESS_PER_HOUR;
    }

    /** 32 random bytes (256 bits): cannot be guessed within the link's lifetime. URL-safe, so no escaping. */
    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** A fast hash is enough here: the token is random and long, unlike a password, so it cannot be brute-forced. */
    private static String sha256(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Every Java runtime has SHA-256", ex);
        }
    }
}
