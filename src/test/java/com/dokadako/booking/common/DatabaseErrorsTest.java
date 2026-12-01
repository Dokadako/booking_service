package com.dokadako.booking.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.util.stream.Stream;

import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.DataIntegrityViolationException;

class DatabaseErrorsTest {

    @Test
    void shouldFindSqlStateOnTheExceptionItself() {
        // given
        SQLException uniqueViolation = sqlException(DatabaseErrors.UNIQUE_VIOLATION);

        // when / then
        assertThat(DatabaseErrors.hasSqlState(uniqueViolation, DatabaseErrors.UNIQUE_VIOLATION)).isTrue();
    }

    @Test
    void shouldFindSqlStateDeepInTheCauseChain() {
        // given: the chain as Spring and Hibernate build it: Spring -> Hibernate -> JDBC
        DataIntegrityViolationException spring = new DataIntegrityViolationException("could not execute statement",
                new ConstraintViolationException("could not execute statement",
                        sqlException(DatabaseErrors.EXCLUSION_VIOLATION), "ex_bookings_room_time_overlap"));

        // when / then
        assertThat(DatabaseErrors.hasSqlState(spring, DatabaseErrors.EXCLUSION_VIOLATION)).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("exceptionsWithoutAUniqueViolation")
    void shouldNotFindSqlStateThatNoSqlExceptionInTheChainCarries(String description, Throwable exception) {
        assertThat(DatabaseErrors.hasSqlState(exception, DatabaseErrors.UNIQUE_VIOLATION)).isFalse();
    }

    static Stream<Arguments> exceptionsWithoutAUniqueViolation() {
        return Stream.of(
                Arguments.of("another SQLState, behind Hibernate's exception",
                        new DataIntegrityViolationException("could not execute statement",
                                new ConstraintViolationException("could not execute statement",
                                        sqlException(DatabaseErrors.EXCLUSION_VIOLATION), "some_constraint"))),
                Arguments.of("SQLException without SQLState",
                        new DataIntegrityViolationException("could not execute statement",
                                new SQLException("no state"))),
                Arguments.of("no cause at all",
                        new DataIntegrityViolationException("not-null property references a null value")),
                Arguments.of("cause chain without SQLException",
                        new DataIntegrityViolationException("could not execute statement",
                                new IllegalStateException("not a JDBC error"))));
    }

    private static SQLException sqlException(String sqlState) {
        return new SQLException("database rejected the row", sqlState);
    }
}
