package com.dokadako.booking.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class AdminPropertiesTest {

    private static final String EMAIL = "admin@example.com";
    private static final String PASSWORD = "admin-password-1";

    /** "é": one character, two bytes in UTF-8. */
    private static final String TWO_BYTE_CHARACTER = "é";

    // --- set or not ---

    @Test
    void shouldBeSetWithEmailAndPassword() {
        assertThat(adminSettings(EMAIL, PASSWORD).isSet()).as("set").isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("neitherEmailNorPassword")
    void shouldNotBeSetWithNeitherEmailNorPassword(String description, String email, String password) {
        assertThat(adminSettings(email, password).isSet()).as("set").isFalse();
    }

    static Stream<Arguments> neitherEmailNorPassword() {
        return Stream.of(
                Arguments.of("no properties", null, null),
                Arguments.of("empty, as application.yml binds unset variables", "", ""),
                Arguments.of("only spaces", "  ", "  "));
    }

    @ParameterizedTest(name = "password \"{0}\"")
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    void shouldRejectEmailWithoutPassword(String password) {
        assertThatThrownBy(() -> adminSettings(EMAIL, password))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("ADMIN_EMAIL is set but ADMIN_PASSWORD is not");
    }

    @ParameterizedTest(name = "email \"{0}\"")
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    void shouldRejectPasswordWithoutEmail(String email) {
        assertThatThrownBy(() -> adminSettings(email, PASSWORD))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("ADMIN_PASSWORD is set but ADMIN_EMAIL is not");
    }

    // --- password length ---

    @Test
    void shouldRejectPasswordShorterThan12Characters() {
        assertThatThrownBy(() -> adminSettings(EMAIL, "a".repeat(11)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("ADMIN_PASSWORD must be at least 12 characters");
    }

    @Test
    void shouldAcceptPasswordOfExactly12Characters() {
        assertThat(adminSettings(EMAIL, "a".repeat(12)).password()).as("password").hasSize(12);
    }

    @Test
    void shouldRejectPasswordOfMoreThan72Bytes() {
        // 72 characters, but 73 bytes: more than BCrypt reads
        assertThatThrownBy(() -> adminSettings(EMAIL, "a".repeat(71) + TWO_BYTE_CHARACTER))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("ADMIN_PASSWORD must be at most 72 bytes");
    }

    @Test
    void shouldAcceptPasswordOfExactly72Bytes() {
        // 36 two-byte characters
        assertThat(adminSettings(EMAIL, TWO_BYTE_CHARACTER.repeat(36)).isSet()).as("set").isTrue();
    }

    // --- at startup ---

    @Test
    void shouldStopTheApplicationFromStartingWithTheMessage() {
        new ApplicationContextRunner()
                .withUserConfiguration(AdminSettings.class)
                .withPropertyValues("app.admin.email=" + EMAIL)
                .run(context -> assertThat(context).as("context").hasFailed()
                        .getFailure().rootCause()
                        .hasMessage("ADMIN_EMAIL is set but ADMIN_PASSWORD is not"));
    }

    // --- rotating the password ---

    @Test
    void shouldNotRotateThePasswordUnlessAdminPasswordRotateIsSet() {
        applicationYmlWith("ADMIN_EMAIL=" + EMAIL, "ADMIN_PASSWORD=" + PASSWORD)
                .run(context -> assertThat(context.getBean(AdminProperties.class).rotatePassword())
                        .as("rotate password").isFalse());
    }

    @Test
    void shouldRotateThePasswordWhenAdminPasswordRotateIsTrue() {
        applicationYmlWith("ADMIN_EMAIL=" + EMAIL, "ADMIN_PASSWORD=" + PASSWORD, "ADMIN_PASSWORD_ROTATE=true")
                .run(context -> assertThat(context.getBean(AdminProperties.class).rotatePassword())
                        .as("rotate password").isTrue());
    }

    // --- helpers ---

    /** Settings without ADMIN_PASSWORD_ROTATE, which none of the checks above depends on. */
    private static AdminProperties adminSettings(String email, String password) {
        return new AdminProperties(email, password, false);
    }

    /**
     * Binds the settings from the real src/main/resources/application.yml, where they come from environment
     * variables, with only these variables set.
     */
    private static ApplicationContextRunner applicationYmlWith(String... environmentVariables) {
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(AdminSettings.class)
                .withPropertyValues(environmentVariables);
    }

    @EnableConfigurationProperties(AdminProperties.class)
    static class AdminSettings {
    }
}
