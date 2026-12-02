package com.dokadako.booking.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springdoc.core.utils.Constants.SPRINGDOC_ENABLED;
import static org.springdoc.core.utils.Constants.SPRINGDOC_SWAGGER_UI_ENABLED;

import java.io.IOException;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

/**
 * The API docs map every endpoint, so they and Swagger UI must be off unless API_DOCS_ENABLED=true. The test
 * profile turns the API docs on (not Swagger UI) for OpenApiIntegrationTest, so instead of starting another
 * application context this reads the real application.yml and resolves its placeholders as the application would.
 * The property names are springdoc's own constants, the ones its auto-configuration checks: if springdoc renamed
 * them, application.yml would no longer set them and this fails.
 */
class ApiDocsSettingsTest {

    @Test
    void shouldTurnApiDocsAndSwaggerUiOffWhenApiDocsEnabledIsNotSet() throws IOException {
        // given
        Environment settings = applicationYmlWith(Map.of());

        // when / then
        assertThat(settings.getProperty(SPRINGDOC_ENABLED, Boolean.class)).as(SPRINGDOC_ENABLED).isFalse();
        assertThat(settings.getProperty(SPRINGDOC_SWAGGER_UI_ENABLED, Boolean.class))
                .as(SPRINGDOC_SWAGGER_UI_ENABLED).isFalse();
    }

    @Test
    void shouldTurnApiDocsAndSwaggerUiOnWhenApiDocsEnabledIsTrue() throws IOException {
        // given: as compose.yaml sets it for local development
        Environment settings = applicationYmlWith(Map.of("API_DOCS_ENABLED", "true"));

        // when / then
        assertThat(settings.getProperty(SPRINGDOC_ENABLED, Boolean.class)).as(SPRINGDOC_ENABLED).isTrue();
        assertThat(settings.getProperty(SPRINGDOC_SWAGGER_UI_ENABLED, Boolean.class))
                .as(SPRINGDOC_SWAGGER_UI_ENABLED).isTrue();
    }

    /** The settings of src/main/resources/application.yml, with only these environment variables set. */
    private static Environment applicationYmlWith(Map<String, String> environmentVariables) throws IOException {
        MockEnvironment environment = new MockEnvironment();
        environmentVariables.forEach(environment::setProperty);
        new YamlPropertySourceLoader()
                .load("application.yml", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);
        return environment;
    }
}
