package com.dokadako.booking.auth;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import com.dokadako.booking.user.User;

/** A password reset link: only the hash of its token is stored (see migration V6). */
@Entity
@Table(name = "password_reset_tokens")
class PasswordResetToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(name = "token_hash", nullable = false, length = 64)
    private String tokenHash;

    @Column(name = "requested_from_ip", nullable = false, length = 45)
    private String requestedFromIp;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "used_at")
    private Instant usedAt;

    protected PasswordResetToken() {
        // for JPA
    }

    PasswordResetToken(User user, String tokenHash, String requestedFromIp, Instant createdAt, Instant expiresAt) {
        this.user = user;
        this.tokenHash = tokenHash;
        this.requestedFromIp = requestedFromIp;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    User getUser() {
        return user;
    }

    /** Stored as the key made from the requesting IP, not the raw IP. */
    ClientIpKey getRequestedFromIp() {
        return new ClientIpKey(requestedFromIp);
    }
}
