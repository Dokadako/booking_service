package com.dokadako.booking.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.validation.beanvalidation.SpringConstraintValidatorFactory;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;

class MaxUtf8BytesValidatorTest {

    /** "é": one character, two bytes in UTF-8. */
    private static final String TWO_BYTE_CHARACTER = "é";

    private static ValidatorFactory validatorFactory;

    @BeforeAll
    static void createValidatorFactory() {
        // Spring creates the validators, as in the application: Hibernate Validator alone needs public ones
        validatorFactory = Validation.byDefaultProvider().configure()
                .constraintValidatorFactory(new SpringConstraintValidatorFactory(new DefaultListableBeanFactory()))
                .buildValidatorFactory();
    }

    @AfterAll
    static void closeValidatorFactory() {
        validatorFactory.close();
    }

    @Test
    void shouldLeaveNullToNotNullAndNotBlank() {
        assertThat(violationsOf(null)).isEmpty();
    }

    @Test
    void shouldAcceptExactly72Bytes() {
        assertThat(violationsOf("a".repeat(72))).isEmpty();
    }

    @Test
    void shouldRejectMoreThan72BytesNamingTheLimit() {
        assertThat(violationsOf("a".repeat(73))).containsExactly("must be at most 72 bytes");
    }

    @Test
    void shouldCountBytesNotCharacters() {
        assertThat(violationsOf(TWO_BYTE_CHARACTER.repeat(36))).as("36 characters, 72 bytes").isEmpty();
        assertThat(violationsOf(TWO_BYTE_CHARACTER.repeat(37))).as("37 characters, 74 bytes")
                .containsExactly("must be at most 72 bytes");
    }

    // --- helpers ---

    /** A value limited like the registration's password. */
    private record Password(@MaxUtf8Bytes(72) String value) {
    }

    /** The messages of the violations, as clients see them in "errors". */
    private static List<String> violationsOf(String password) {
        return validatorFactory.getValidator().validate(new Password(password)).stream()
                .map(ConstraintViolation::getMessage)
                .toList();
    }
}
