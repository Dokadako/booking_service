package com.dokadako.booking.auth;

import java.time.Clock;
import java.time.Instant;

import org.springframework.scheduling.annotation.Async;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.dokadako.booking.common.BadRequestException;
import com.dokadako.booking.config.BackgroundWorkConfig;
import com.dokadako.booking.user.User;

/**
 * Password reset by an emailed one-time link. Completing a reset also unblocks logins from the IP the reset was
 * requested from (see {@link LoginThrottle}).
 */
@Service
class PasswordResetService {

    static final String INVALID_LINK = "This link is invalid or has expired; request a new one";

    private final PasswordResetLinks links;
    private final PasswordResetMailer mailer;
    private final PasswordResetTokenRepository tokenRepository;
    private final AdvisoryLocks locks;
    private final LoginThrottle loginThrottle;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    PasswordResetService(PasswordResetLinks links, PasswordResetMailer mailer,
                         PasswordResetTokenRepository tokenRepository, AdvisoryLocks locks,
                         LoginThrottle loginThrottle, PasswordEncoder passwordEncoder, Clock clock) {
        this.links = links;
        this.mailer = mailer;
        this.tokenRepository = tokenRepository;
        this.locks = locks;
        this.loginThrottle = loginThrottle;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    /**
     * Creates a link and emails it, if the email is registered and the hourly caps allow.
     * <p>
     * Runs in the background, on its own small thread pool: the caller answers at once and the same way in every
     * case, so neither the answer nor its timing reveals whether the email is registered (a registered one costs
     * database writes and an email). The link is created in its own transaction, which has ended before the email
     * is sent, so a slow mail server never holds a database connection. If something fails here, Spring logs the
     * exception; the caller has already answered.
     */
    @Async(BackgroundWorkConfig.PASSWORD_RESET_EXECUTOR)
    void requestReset(String email, String clientIp) {
        links.createIfAllowed(email, clientIp).ifPresent(mailer::send);
    }

    @Transactional
    void confirm(String token, String newPassword) {
        String tokenHash = Hashes.sha256(token);
        // Lock the account before the link, as creating a link does: two links of one account confirmed at the
        // same moment would otherwise each lock their own link and then wait for the other's (a deadlock).
        long userId = tokenRepository.findUserIdByTokenHash(tokenHash)
                .orElseThrow(() -> new BadRequestException(INVALID_LINK));
        locks.lock(AdvisoryLocks.Kind.RESET_ACCOUNT, Long.toString(userId));
        Instant now = Instant.now(clock);
        PasswordResetToken link = tokenRepository.findUsableForUpdate(tokenHash, now)
                .orElseThrow(() -> new BadRequestException(INVALID_LINK));
        User user = link.getUser();
        user.changePasswordHash(passwordEncoder.encode(newPassword));
        // Uses up this link and every other open link of the account, so an older email cannot be used later.
        tokenRepository.useUpAllOpenLinks(userId, now);
        loginThrottle.unblock(link.getRequestedFromIp());
    }
}
