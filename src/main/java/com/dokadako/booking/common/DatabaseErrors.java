package com.dokadako.booking.common;

import java.sql.SQLException;

/** Reads the PostgreSQL error code (SQLState) out of a data-access exception. */
public final class DatabaseErrors {

    /** A unique index rejected a duplicate value. */
    public static final String UNIQUE_VIOLATION = "23505";

    /** An exclusion constraint rejected a row, for example an overlapping time range. */
    public static final String EXCLUSION_VIOLATION = "23P01";

    private DatabaseErrors() {
    }

    /** Whether any {@link SQLException} in the cause chain carries this SQLState. */
    public static boolean hasSqlState(Throwable ex, String sqlState) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sqlException && sqlState.equals(sqlException.getSQLState())) {
                return true;
            }
        }
        return false;
    }
}
