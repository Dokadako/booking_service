package com.dokadako.booking.config;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;

import com.dokadako.booking.AbstractIntegrationTest;
import com.dokadako.booking.auth.JwtProperties;

/**
 * The decoder accepts only tokens this service could have issued. Every token here is signed with the test key,
 * so the signature is valid and only the claim a test changes decides. The decoder checks expiry against the
 * system clock, so the times here are relative to now, with margins of an hour.
 */
class JwtDecoderIntegrationTest extends AbstractIntegrationTest {

    @Value("${app.jwt.secret}")
    private String testKeyBase64;

    @Test
    void shouldAcceptTokenWithThisServicesIssuerAndAnExpiry() throws Exception {
        // given
        String token = signedWithTestKey(validClaims());

        // when / then
        getRoomsWith(token)
                .andExpect(status().isOk());
    }

    @Test
    void shouldRejectTokenFromAnotherIssuer() throws Exception {
        // given
        String token = signedWithTestKey(validClaims().issuer("another-service"));

        // when / then
        getRoomsWith(token)
                .andExpect(rejectedBecause("The iss claim is not valid"));
    }

    @Test
    void shouldRejectTokenWithoutIssuer() throws Exception {
        // given
        String token = signedWithTestKey(validClaims().claims(claims -> claims.remove(JwtClaimNames.ISS)));

        // when / then
        getRoomsWith(token)
                .andExpect(rejectedBecause("The iss claim is not valid"));
    }

    @Test
    void shouldRejectTokenWithoutExpiry() throws Exception {
        // given: without exp, a stolen token would stay valid forever
        String token = signedWithTestKey(validClaims().claims(claims -> claims.remove(JwtClaimNames.EXP)));

        // when / then
        getRoomsWith(token)
                .andExpect(rejectedBecause("The exp claim is not valid"));
    }

    @Test
    void shouldRejectExpiredToken() throws Exception {
        // given: expired an hour ago, far beyond the decoder's 60-second allowance for clock skew
        Instant anHourAgo = Instant.now().minus(Duration.ofHours(1));
        String token = signedWithTestKey(validClaims()
                .issuedAt(anHourAgo.minus(Duration.ofMinutes(15)))
                .expiresAt(anHourAgo));

        // when / then
        getRoomsWith(token)
                .andExpect(rejectedBecause("Jwt expired at"));
    }

    @Test
    void shouldRejectTokenSignedWithAnotherKey() throws Exception {
        // given: the claims are valid, the signature is not
        SecretKey anotherKey = hmacKey("another-key-of-at-least-32-bytes!!".getBytes(StandardCharsets.UTF_8));
        String token = signedWith(anotherKey, validClaims());

        // when / then
        getRoomsWith(token)
                .andExpect(rejectedBecause("Signed JWT rejected"));
    }

    // --- helpers ---

    /** Claims as TokenService writes them for a user, valid for the next 15 minutes. */
    private static JwtClaimsSet.Builder validClaims() {
        Instant now = Instant.now();
        return JwtClaimsSet.builder()
                .issuer(JwtProperties.ISSUER)
                .issuedAt(now)
                .expiresAt(now.plus(Duration.ofMinutes(15)))
                .subject("1")
                .claim("roles", List.of("USER"));
    }

    /** A "Bearer ..." value signed with the key of application-test.yml, the one the application uses. */
    private String signedWithTestKey(JwtClaimsSet.Builder claims) {
        return signedWith(hmacKey(Base64.getDecoder().decode(testKeyBase64)), claims);
    }

    private static SecretKey hmacKey(byte[] bytes) {
        return new SecretKeySpec(bytes, "HmacSHA256");
    }

    private static String signedWith(SecretKey key, JwtClaimsSet.Builder claims) {
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = NimbusJwtEncoder.withSecretKey(key).build()
                .encode(JwtEncoderParameters.from(header, claims.build()))
                .getTokenValue();
        return "Bearer " + token;
    }

    private ResultActions getRoomsWith(String token) throws Exception {
        return mockMvc.perform(get("/api/rooms").header(HttpHeaders.AUTHORIZATION, token));
    }

    /** 401, with the reason Spring Security gives for refusing the token in the WWW-Authenticate header. */
    private static ResultMatcher rejectedBecause(String reason) {
        return result -> {
            status().isUnauthorized().match(result);
            header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("error=\"invalid_token\"")).match(result);
            header().string(HttpHeaders.WWW_AUTHENTICATE, containsString(reason)).match(result);
        };
    }
}
