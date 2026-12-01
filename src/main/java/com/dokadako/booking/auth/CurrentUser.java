package com.dokadako.booking.auth;

import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import com.dokadako.booking.user.Role;

/** The authenticated caller, read from the verified JWT. */
public record CurrentUser(long id, boolean admin) {

    private static final String ADMIN_AUTHORITY = "ROLE_" + Role.ADMIN.name();

    /** The token subject is the user id (TokenService); its roles become ROLE_* authorities (SecurityConfig). */
    public static CurrentUser from(JwtAuthenticationToken token) {
        long id = Long.parseLong(token.getToken().getSubject());
        boolean admin = token.getAuthorities().stream()
                .anyMatch(authority -> ADMIN_AUTHORITY.equals(authority.getAuthority()));
        return new CurrentUser(id, admin);
    }
}
