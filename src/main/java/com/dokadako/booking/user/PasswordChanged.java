package com.dokadako.booking.user;

/**
 * Published when a password is replaced outside the reset flow, so that reset links sent before can no longer be
 * used. An event, because the user package must not depend on the auth package that owns those links.
 */
public record PasswordChanged(long userId) {
}
