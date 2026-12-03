package com.dokadako.booking.auth;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.dokadako.booking.user.Emails;
import com.dokadako.booking.user.User;
import com.dokadako.booking.user.UserRepository;

/**
 * Creates reset links in the database. A separate bean from {@link PasswordResetService}, so that its transaction
 * has ended — and the database connection is back in the pool — before the email is sent.
 */
@Service
class PasswordResetLinks {

    /** Caps on reset emails in the last hour, so the form cannot be used to flood someone's inbox. */
    static final int MAX_EMAILS_PER_ACCOUNT_PER_HOUR = 3;
    static final int MAX_EMAILS_PER_IP_PER_HOUR = 10;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final PasswordResetTokenRepository tokenRepository;
    private final AdvisoryLocks locks;
    private final PasswordResetProperties properties;
    private final Clock clock;

    PasswordResetLinks(UserRepository userRepository, PasswordResetTokenRepository tokenRepository,
                       AdvisoryLocks locks, PasswordResetProperties properties, Clock clock) {
        this.userRepository = userRepository;
        this.tokenRepository = tokenRepository;
        this.locks = locks;
        this.properties = properties;
        this.clock = clock;
    }

    /** A new link for the account, or nothing if the email is not registered or an hourly cap is reached. */
    @Transactional
    Optional<NewResetLink> createIfAllowed(String email, String clientIp) {
        Optional<User> found = userRepository.findByEmail(Emails.normalize(email));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        User user = found.get();
        String ip = ClientIps.key(clientIp);
        // Requests from the same IP or for the same account are counted one after another; without the locks,
        // parallel requests all counted below the cap and all sent an email. The IP is always locked before
        // the account, so two requests cannot deadlock.
        locks.lock(AdvisoryLocks.Kind.RESET_IP, ip);
        locks.lock(AdvisoryLocks.Kind.RESET_ACCOUNT, user.getId().toString());
        Instant now = Instant.now(clock);
        if (tooManyEmailsInLastHour(user, ip, now)) {
            return Optional.empty();
        }
        String token = newToken();
        tokenRepository.save(new PasswordResetToken(user, Hashes.sha256(token), ip, now, now.plus(properties.ttl())));
        return Optional.of(new NewResetLink(user.getId(), user.getEmail(), token));
    }

    private boolean tooManyEmailsInLastHour(User user, String ip, Instant now) {
        Instant hourAgo = now.minus(Duration.ofHours(1));
        return tokenRepository.countByUserIdAndCreatedAtAfter(user.getId(), hourAgo)
                >= MAX_EMAILS_PER_ACCOUNT_PER_HOUR
                || tokenRepository.countByRequestedFromIpAndCreatedAtAfter(ip, hourAgo) >= MAX_EMAILS_PER_IP_PER_HOUR;
    }

    /** 32 random bytes (256 bits): cannot be guessed within the link's lifetime. URL-safe, so no escaping. */
    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
