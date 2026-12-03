package com.dokadako.booking.auth;

/** A reset link that was just created and must be emailed; the token exists only here and in the email. */
record NewResetLink(long userId, String email, String token) {
}
