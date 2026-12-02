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

    private final UserRepository userRepository;
    private final PasswordResetTokenRepository tokenRepository;
    private final LoginThrottle loginThrottle;
    private final PasswordEncoder passwordEncoder;
    private final ApplicationEventPublisher events;
    private final PasswordResetProperties properties;
    private final Clock clock;

    PasswordResetService(UserRepository userRepository, PasswordResetTokenRepository tokenRepository,
                         LoginThrottle loginThrottle, PasswordEncoder passwordEncoder,
                         ApplicationEventPublisher events, PasswordResetProperties properties, Clock clock) {
        this.userRepository = userRepository;
        this.tokenRepository = tokenRepository;
        this.loginThrottle = loginThrottle;
        this.passwordEncoder = passwordEncoder;
        this.events = events;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Creates a link and has it emailed, if the email is registered and the hourly caps allow. The caller answers
     * the same way in every case, so the answer does not reveal whether the email is registered.
     */
    @Transactional
    void request(String email, String clientIp) {
        Optional<User> user = userRepository.findByEmail(Emails.normalize(email));
        if (user.isEmpty() || tooManyRecentEmails(user.get(), clientIp)) {
            return;
        }
        String token = newToken();
        Instant now = Instant.now(clock);
        tokenRepository.save(new PasswordResetToken(user.get(), sha256(token), clientIp, now,
                now.plus(properties.ttl())));
        events.publishEvent(new PasswordResetRequested(user.get().getEmail(), token));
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
