package com.dokadako.booking.user;

import java.nio.charset.StandardCharsets;

/**
 * BCrypt reads at most 72 bytes of a password. Spring Security's encoder refuses to hash a longer one, and when
 * checking it ignores everything after byte 72 — so for a password of exactly 72 bytes, that password followed
 * by anything would also match. Therefore every password is limited to 72 bytes when it is set (registration,
 * ADMIN_PASSWORD), and a longer one is never accepted at login.
 */
public final class Passwords {

    public static final int MAX_BYTES = 72;

    private Passwords() {
    }

    public static boolean fitsBCrypt(String password) {
        return password.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES;
    }
}
