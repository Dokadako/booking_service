package com.dokadako.booking.auth;

/** Published when a reset link is created; the token travels only in memory and in the email. */
record PasswordResetRequested(long userId, String email, String token) {
}
