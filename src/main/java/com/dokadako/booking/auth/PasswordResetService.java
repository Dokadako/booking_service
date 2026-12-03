package com.dokadako.booking.auth;

import java.time.Clock;
import java.time.Instant;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.dokadako.booking.common.BadRequestException;
import com.dokadako.booking.user.User;

/**
 * Password reset by an emailed one-time link. Completing a reset also unblocks logins from the IP the reset was
 * requested from (see {@link LoginThrottle}).
 */
@Service
class PasswordResetService {

    static final String INVALID_LINK = "This link is invalid or has expired; request a new one";

    private final ResetRequestLimiter limiter;
    private final PasswordResetWorker worker;
    private final PasswordResetTokenRepository tokenRepository;
    private final AdvisoryLocks locks;
    private final LoginThrottle loginThrottle;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    PasswordResetService(ResetRequestLimiter limiter, PasswordResetWorker worker,
                         PasswordResetTokenRepository tokenRepository, AdvisoryLocks locks,
                         LoginThrottle loginThrottle, PasswordEncoder passwordEncoder, Clock clock) {
        this.limiter = limiter;
        this.worker = worker;
        this.tokenRepository = tokenRepository;
        this.locks = locks;
        this.loginThrottle = loginThrottle;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    /**
     * Has a link created and emailed, if the email is registered and the limits allow. Returns at once: the work
     * happens in the background ({@link PasswordResetWorker}), so the caller answers the same way, and as fast, in
     * every case — neither the answer nor its timing reveals whether the email is registered. Requests over the
     * per-IP rate ({@link ResetRequestLimiter}) are not processed at all.
     */
    void requestReset(String email, String clientIp) {
        ClientIpKey ip = ClientIps.key(clientIp);
        if (limiter.tryAcquire(ip)) {
            worker.process(email, ip);
        }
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
