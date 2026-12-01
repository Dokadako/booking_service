package com.dokadako.booking.user;

import java.util.Locale;

public final class Emails {

    private Emails() {
    }

    /** Emails are compared case-insensitively: stored and looked up trimmed and lower-cased. */
    public static String normalize(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
