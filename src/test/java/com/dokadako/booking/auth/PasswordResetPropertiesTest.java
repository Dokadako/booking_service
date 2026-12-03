package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * PASSWORD_RESET_URL, the link's lifetime and MAIL_FROM are checked when the application starts, so a mistake stops
 * it instead of emailing tokens to the wrong place, or over plain http.
 */
class PasswordResetPropertiesTest {

    private static final String URL = "https://booking.example/reset-password";
    private static final Duration TTL = Duration.ofMinutes(10);
    private static final String MAIL_FROM = "no-reply@booking.example";

    private static final String URL_MISSING = "PASSWORD_RESET_URL must be set, without '?' or '#'";
    private static final String URL_NOT_HTTPS = "PASSWORD_RESET_URL must use https (http only for localhost)";
    private static final String TTL_OUT_OF_RANGE = "app.password-reset.ttl must be positive and at most 1 hour";
    private static final String MAIL_FROM_MISSING = "MAIL_FROM must be set";

    // --- the URL ---

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {
            "https://booking.example/reset-password",
            "http://localhost:3000/reset-password",
            "http://localhost/reset-password"})
    void shouldAcceptAnHttpsUrlOrHttpForLocalhost(String url) {
        assertThat(new PasswordResetProperties(url, TTL, MAIL_FROM).url()).as("url").isEqualTo(url);
    }

    @ParameterizedTest(name = "\"{0}\"")
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    void shouldRejectAMissingUrl(String url) {
        assertRejected(url, TTL, MAIL_FROM, URL_MISSING);
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"https://booking.example/reset?lang=en", "https://booking.example/#/reset"})
    void shouldRejectAUrlWithAQueryOrFragment(String url) {
        // the mailer appends "?token=...": after a '?' or '#' the token would end up in the wrong place
        assertRejected(url, TTL, MAIL_FROM, URL_MISSING);
    }

    @Test
    void shouldRejectPlainHttpForAnotherHost() {
        assertRejected("http://booking.example/reset-password", TTL, MAIL_FROM, URL_NOT_HTTPS);
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"http://localhost.attacker.example/reset", "http://localhost@attacker.example/reset"})
    void shouldRejectPlainHttpForAHostThatOnlyBeginsLikeLocalhost(String url) {
        // the first is a host under attacker.example; in the second, "localhost" is a user name for attacker.example
        assertRejected(url, TTL, MAIL_FROM, URL_NOT_HTTPS);
    }

    // --- the link's lifetime ---

    @Test
    void shouldAcceptALifetimeOfExactlyAnHour() {
        assertThat(new PasswordResetProperties(URL, Duration.ofHours(1), MAIL_FROM).ttl()).as("ttl")
                .isEqualTo(Duration.ofHours(1));
    }

    @Test
    void shouldRejectALifetimeOfMoreThanAnHour() {
        assertRejected(URL, Duration.ofHours(1).plusSeconds(1), MAIL_FROM, TTL_OUT_OF_RANGE);
    }

    @Test
    void shouldRejectALifetimeOfZero() {
        assertRejected(URL, Duration.ZERO, MAIL_FROM, TTL_OUT_OF_RANGE);
    }

    @Test
    void shouldRejectANegativeLifetime() {
        assertRejected(URL, Duration.ofMinutes(-10), MAIL_FROM, TTL_OUT_OF_RANGE);
    }

    @Test
    void shouldRejectAMissingLifetime() {
        assertRejected(URL, null, MAIL_FROM, TTL_OUT_OF_RANGE);
    }

    // --- the sender ---

    @ParameterizedTest(name = "\"{0}\"")
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    void shouldRejectAMissingSender(String mailFrom) {
        assertRejected(URL, TTL, mailFrom, MAIL_FROM_MISSING);
    }

    // --- at startup, with application.yml ---

    @Test
    void shouldNotStartWithoutPasswordResetUrl() {
        applicationYmlWith("MAIL_FROM=" + MAIL_FROM)
                .run(context -> assertThat(context).as("context").hasFailed()
                        .getFailure().rootCause().hasMessage(URL_MISSING));
    }

    @Test
    void shouldNotStartWithoutMailFrom() {
        applicationYmlWith("PASSWORD_RESET_URL=" + URL)
                .run(context -> assertThat(context).as("context").hasFailed()
                        .getFailure().rootCause().hasMessage(MAIL_FROM_MISSING));
    }

    @Test
    void shouldStartWithPasswordResetUrlAndMailFrom() {
        applicationYmlWith("PASSWORD_RESET_URL=" + URL, "MAIL_FROM=" + MAIL_FROM)
                .run(context -> assertThat(context.getBean(PasswordResetProperties.class))
                        .as("settings bound from application.yml")
                        .isEqualTo(new PasswordResetProperties(URL, TTL, MAIL_FROM)));
    }

    // --- helpers ---

    private static void assertRejected(String url, Duration ttl, String mailFrom, String message) {
        assertThatThrownBy(() -> new PasswordResetProperties(url, ttl, mailFrom))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }

    /**
     * Binds the settings from the real src/main/resources/application.yml, where they come from environment
     * variables without defaults, with only these variables set.
     */
    private static ApplicationContextRunner applicationYmlWith(String... environmentVariables) {
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(PasswordResetSettings.class)
                .withPropertyValues(environmentVariables);
    }

    @EnableConfigurationProperties(PasswordResetProperties.class)
    static class PasswordResetSettings {
    }
}
