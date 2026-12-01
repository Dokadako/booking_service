package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class CurrentUserTest {

    @Test
    void shouldReadAdminFromTokenWithAdminRole() {
        // given
        JwtAuthenticationToken token = tokenFor("7", "ROLE_ADMIN");

        // when / then
        assertThat(CurrentUser.from(token)).isEqualTo(new CurrentUser(7, true));
    }

    @Test
    void shouldReadUserFromTokenWithUserRole() {
        // given
        JwtAuthenticationToken token = tokenFor("7", "ROLE_USER");

        // when / then
        assertThat(CurrentUser.from(token)).isEqualTo(new CurrentUser(7, false));
    }

    /** A verified token as SecurityConfig builds it: the subject is the user id, roles become ROLE_* authorities. */
    private static JwtAuthenticationToken tokenFor(String subject, String authority) {
        Jwt jwt = Jwt.withTokenValue("token-value")
                .header("alg", "HS256")
                .subject(subject)
                .build();
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority(authority)));
    }
}
