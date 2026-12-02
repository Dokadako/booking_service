package com.dokadako.booking.auth;

import java.time.Instant;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

interface PasswordResetTokenRepository extends JpaRepository<PasswordResetToken, Long> {

    long countByUserIdAndCreatedAtAfter(long userId, Instant since);

    long countByRequestedFromIpAndCreatedAtAfter(String ip, Instant since);

    /**
     * A link that is neither used nor expired, locked until the transaction ends: if the same link is submitted
     * twice at once, the second request waits, then finds it used.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select t from PasswordResetToken t
            where t.tokenHash = :tokenHash and t.usedAt is null and t.expiresAt > :now""")
    Optional<PasswordResetToken> findUsableForUpdate(String tokenHash, Instant now);

    /** Uses up every open link of the user, so an older email cannot change the password again. */
    @Modifying
    @Query("update PasswordResetToken t set t.usedAt = :now where t.user.id = :userId and t.usedAt is null")
    void useUpAllOpenLinks(long userId, Instant now);
}
