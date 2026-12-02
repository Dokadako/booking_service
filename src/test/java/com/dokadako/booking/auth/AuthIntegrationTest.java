package com.dokadako.booking.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpHeaders;

import com.dokadako.booking.AbstractIntegrationTest;

class AuthIntegrationTest extends AbstractIntegrationTest {

    /** "é": one character, two bytes in UTF-8. */
    private static final String TWO_BYTE_CHARACTER = "é";

    // --- register ---

    @Test
    void shouldRegisterAndReturnToken() throws Exception {
        postRegistration(uniqueEmail(), "password123")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.tokenType").value("Bearer"));
    }

    @Test
    void shouldRejectDuplicateEmailIgnoringCase() throws Exception {
        String email = uniqueEmail();
        registerAndLogin(email);

        postRegistration(email.toUpperCase(), "password123")
                .andExpect(status().isConflict());
    }

    @Test
    void shouldRejectInvalidRegistrationInput() throws Exception {
        postRegistration("not-an-email", "short")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.email").exists())
                .andExpect(jsonPath("$.errors.password").exists());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("passwordsOfAtMost72CharactersButMoreThan72Bytes")
    void shouldRejectPasswordOfMoreThan72Bytes(String description, String password) throws Exception {
        // BCrypt reads at most 72 bytes: Spring Security's encoder refuses to hash a longer password, and when
        // checking one it ignores everything after byte 72. The limit is in bytes, not characters.
        postRegistration(uniqueEmail(), password)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Validation failed"))
                .andExpect(jsonPath("$.errors.password").value("must be at most 72 bytes"));
    }

    static Stream<Arguments> passwordsOfAtMost72CharactersButMoreThan72Bytes() {
        return Stream.of(
                Arguments.of("72 two-byte characters: 144 bytes", TWO_BYTE_CHARACTER.repeat(72)),
                Arguments.of("71 one-byte and 1 two-byte character: 73 bytes", "a".repeat(71) + TWO_BYTE_CHARACTER));
    }

    @Test
    void shouldRegisterAndLogInWithPasswordOfExactly72Bytes() throws Exception {
        // given: 36 two-byte characters
        String email = uniqueEmail();
        String password = TWO_BYTE_CHARACTER.repeat(36);

        // when / then
        postRegistration(email, password)
                .andExpect(status().isCreated());
        login(email, password);
    }

    // --- login ---

    @Test
    void shouldLoginWithCorrectPassword() throws Exception {
        String email = uniqueEmail();
        registerAndLogin(email);

        login(email, "password123");
    }

    @Test
    void shouldRejectWrongPasswordWithSameErrorAsUnknownEmail() throws Exception {
        String email = uniqueEmail();
        registerAndLogin(email);

        for (String candidate : new String[] {email, uniqueEmail()}) {
            postLogin(candidate, "wrong-password")
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.detail").value("Invalid email or password"));
        }
    }

    @Test
    void shouldRejectLoginFieldsLongerThan255Characters() throws Exception {
        postLogin("a".repeat(256), "a".repeat(256))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.email").exists())
                .andExpect(jsonPath("$.errors.password").exists());
    }

    @Test
    void shouldNotRejectLoginFieldsOfExactly255CharactersAsInvalidInput() throws Exception {
        // within the size limits, so not a 400; such a password can never be right, so the usual 401
        postLogin("a".repeat(255), "a".repeat(255))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid email or password"));
    }

    @Test
    void shouldRejectTheRegisteredPasswordFollowedByMoreCharacters() throws Exception {
        // given: a password of exactly 72 bytes, all that BCrypt reads
        String email = uniqueEmail();
        String password = "a".repeat(72);
        postRegistration(email, password)
                .andExpect(status().isCreated());

        // when / then: BCrypt alone would ignore the 73rd byte and let this one in
        postLogin(email, password + "x")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Invalid email or password"));
        // and the password itself still works
        login(email, password);
    }

    // --- tokens ---

    @Test
    void shouldRejectRequestsWithoutOrWithForgedToken() throws Exception {
        mockMvc.perform(get("/api/rooms"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/rooms").header(HttpHeaders.AUTHORIZATION, "Bearer forged.token.value"))
                .andExpect(status().isUnauthorized());
    }
}
