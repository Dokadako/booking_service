package com.dokadako.booking.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.tomcat.autoconfigure.TomcatServerProperties;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

/**
 * Which client IP the login limits see. Behind a proxy, Tomcat reads it from X-Forwarded-For, but only when the request
 * comes from a proxy listed in TRUSTED_PROXIES; unless that is set, no proxy is trusted (Tomcat's and Spring Boot's own
 * default trusts every private network, so anyone on a campus LAN could write their own "IP"). MockMvc does not run
 * Tomcat's valves, so this checks what application.yml hands Spring Boot. That Spring Boot passes an empty list on to
 * Tomcat, which then trusts no proxy, is their code (TomcatWebServerFactoryCustomizer, RemoteIpValve).
 */
class ClientIpSettingsTest {

    private static final String TRUSTED_PROXIES = "server.tomcat.remoteip.internal-proxies";

    @Test
    void shouldTrustNoProxyUnlessTrustedProxiesIsSet() throws IOException {
        // given
        Environment settings = applicationYmlWith(Map.of());

        // when / then: empty, and it replaces Spring Boot's default list of private networks
        assertThat(settings.getProperty(TRUSTED_PROXIES)).as(TRUSTED_PROXIES).isEmpty();
        assertThat(tomcatSettings(settings).getRemoteip().getInternalProxies()).as("proxies Tomcat trusts").isEmpty();
    }

    @Test
    void shouldTrustTheProxiesTrustedProxiesNames() throws IOException {
        // given: the proxy's network, as README says to set it
        Environment settings = applicationYmlWith(Map.of("TRUSTED_PROXIES", "10.0.4.0/24"));

        // when / then
        assertThat(tomcatSettings(settings).getRemoteip().getInternalProxies()).as("proxies Tomcat trusts")
                .isEqualTo("10.0.4.0/24");
    }

    @Test
    void shouldReadNoForwardedHeadersUnlessForwardHeadersStrategyIsSet() throws IOException {
        // given
        Environment settings = applicationYmlWith(Map.of());

        // when / then: without a proxy, X-Forwarded-For is the client's own writing
        assertThat(settings.getProperty("server.forward-headers-strategy")).as("server.forward-headers-strategy")
                .isEqualTo("none");
    }

    // --- helpers ---

    /** The settings of src/main/resources/application.yml, with only these environment variables set. */
    private static Environment applicationYmlWith(Map<String, String> environmentVariables) throws IOException {
        MockEnvironment environment = new MockEnvironment();
        environmentVariables.forEach(environment::setProperty);
        new YamlPropertySourceLoader()
                .load("application.yml", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);
        return environment;
    }

    /** Tomcat's settings as Spring Boot binds them from the environment, its own defaults included. */
    private static TomcatServerProperties tomcatSettings(Environment environment) {
        return Binder.get(environment).bindOrCreate("server.tomcat", TomcatServerProperties.class);
    }
}
