package com.dokadako.booking.auth;

import java.time.Clock;
import java.time.Instant;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.dokadako.booking.user.PasswordChanged;

/** Uses up a user's open reset links when their password is replaced in another way (see PasswordChanged). */
@Component
class OpenLinksOnPasswordChange {

    private final PasswordResetTokenRepository tokenRepository;
    private final Clock clock;

    OpenLinksOnPasswordChange(PasswordResetTokenRepository tokenRepository, Clock clock) {
        this.tokenRepository = tokenRepository;
        this.clock = clock;
    }

    /** Runs inside the publisher's transaction, so the password and the links change together. */
    @EventListener
    void useUpOpenLinks(PasswordChanged event) {
        tokenRepository.useUpAllOpenLinks(event.userId(), Instant.now(clock));
    }
}
