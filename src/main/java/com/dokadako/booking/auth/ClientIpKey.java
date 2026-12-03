package com.dokadako.booking.auth;

/**
 * A client IP turned into the key that limits count by ({@link ClientIps#key}). A type of its own, so the compiler
 * stops a raw IP from being passed where a key is expected, or a key from being turned into a key again.
 */
record ClientIpKey(String value) {
}
