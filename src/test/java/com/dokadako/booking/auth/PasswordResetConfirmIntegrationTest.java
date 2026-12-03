package com.dokadako.booking.auth;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;

/** Using a reset link: the new password, which links stay usable, and lifting the requesting IP's login block. */
class PasswordResetConfirmIntegrationTest extends AbstractPasswordResetIntegrationTest {

    /** "é": one character, two bytes in UTF-8. */
    private static final String TWO_BYTE_CHARACTER = "é";

    // --- the link ---

    @Test
    void shouldSetTheNewPasswordWithTheEmailedLink() throws Exception {
        // given
        String email = registerNewUser();
        String token = requestResetAndReadToken(email);

        // when
        postConfirmation(token, NEW_PASSWORD)
                .andExpect(status().isNoContent());

        // then
        postLoginFrom(clientIp, email, NEW_PASSWORD)
                .andExpect(status().isOk());
        postLoginFrom(clientIp, email, REGISTERED_PASSWORD)
                .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldRejectALinkThatHasBeenUsed() throws Exception {
        // given
        String email = registerNewUser();
        String token = requestResetAndReadToken(email);
        postConfirmation(token, NEW_PASSWORD)
                .andExpect(status().isNoContent());

        // when / then
        postConfirmation(token, "another-new-password")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(PasswordResetService.INVALID_LINK));
        // and the password stays the one set first
        postLoginFrom(clientIp, email, NEW_PASSWORD)
                .andExpect(status().isOk());
    }

    @Test
    void shouldRejectAnExpiredLink() throws Exception {
        // given: a link that expired a minute ago
        String email = registerNewUser();
        String token = requestResetAndReadToken(email);
        expireTheLinksOf(email);

        // when / then
        postConfirmation(token, NEW_PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(PasswordResetService.INVALID_LINK));
        // and the password has not changed
        postLoginFrom(clientIp, email, REGISTERED_PASSWORD)
                .andExpect(status().isOk());
    }

    @Test
    void shouldRejectATokenThatNoEmailContained() throws Exception {
        postConfirmation("made-up-token-that-no-email-contained", NEW_PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(PasswordResetService.INVALID_LINK));
    }

    @Test
    void shouldUseUpTheAccountsOtherLinksWhenOneIsUsed() throws Exception {
        // given: two emails, each with a link
        String email = registerNewUser();
        String firstLink = requestResetAndReadToken(email);
        String secondLink = requestResetAndReadToken(email);

        // when
        postConfirmation(firstLink, NEW_PASSWORD)
                .andExpect(status().isNoContent());

        // then: the other email can no longer change the password
        postConfirmation(secondLink, "another-new-password")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(PasswordResetService.INVALID_LINK));
    }

    @Test
    void shouldLeaveTheLinksOfOtherAccountsUsable() throws Exception {
        // given: a link each for two accounts; one of them is used
        String oneAccount = registerNewUser();
        String otherAccount = registerNewUser();
        String oneLink = requestResetAndReadToken(oneAccount);
        String otherLink = requestResetAndReadToken(otherAccount);
        postConfirmation(oneLink, NEW_PASSWORD)
                .andExpect(status().isNoContent());

        // when / then
        postConfirmation(otherLink, NEW_PASSWORD)
                .andExpect(status().isNoContent());
    }

    // --- the login block ---

    @Test
    void shouldUnblockTheIpTheResetWasRequestedFromEvenWhenCompletedFromAnother() throws Exception {
        // given: a blocked IP asks for a reset
        String email = registerNewUser();
        blockLoginsFrom(clientIp);
        String token = requestResetAndReadToken(email);

        // when: the link is opened on another device, e.g. a phone on mobile data
        postConfirmationFrom(uniqueClientIp(), token, NEW_PASSWORD)
                .andExpect(status().isNoContent());

        // then
        postLoginFrom(clientIp, email, NEW_PASSWORD)
                .andExpect(status().isOk());
    }

    @Test
    void shouldUnblockTheWholeIpv6NetworkTheResetWasRequestedFrom() throws Exception {
        // given: a /64 blocked by failures from one of its addresses; the reset is requested from another one
        String network = uniqueIpv6Network();
        String email = registerNewUser();
        blockLoginsFrom(network + "::5");
        requestResetFrom(network + "::1", email);
        String token = tokenIn(awaitEmailsTo(email, 1).getFirst());

        // when
        postConfirmation(token, NEW_PASSWORD)
                .andExpect(status().isNoContent());

        // then: a third address of that /64 may log in again
        postLoginFrom(network + "::9", email, NEW_PASSWORD)
                .andExpect(status().isOk());
    }

    @Test
    void shouldLeaveOtherBlockedIpsBlocked() throws Exception {
        // given: two blocked IPs; the reset is requested from this test's
        String email = registerNewUser();
        String otherBlockedIp = uniqueClientIp();
        blockLoginsFrom(clientIp);
        blockLoginsFrom(otherBlockedIp);
        String token = requestResetAndReadToken(email);

        // when
        postConfirmation(token, NEW_PASSWORD)
                .andExpect(status().isNoContent());

        // then: only the IP the reset was requested from may log in again
        postLoginFrom(otherBlockedIp, email, NEW_PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.detail").value(LoginThrottle.BLOCKED_MESSAGE));
    }

    // --- the new password ---

    @Test
    void shouldRejectANewPasswordShorterThan8Characters() throws Exception {
        // given
        String token = requestResetAndReadToken(registerNewUser());

        // when / then
        postConfirmation(token, "7-chars")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.newPassword").exists());
    }

    @Test
    void shouldRejectANewPasswordOfMoreThan72Bytes() throws Exception {
        // given: 72 characters, but 73 bytes, more than BCrypt reads
        String token = requestResetAndReadToken(registerNewUser());

        // when / then
        postConfirmation(token, "a".repeat(71) + TWO_BYTE_CHARACTER)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.newPassword").value("must be at most 72 bytes"));
    }

    @Test
    void shouldAcceptANewPasswordOfExactly72Bytes() throws Exception {
        // given: 36 two-byte characters
        String email = registerNewUser();
        String token = requestResetAndReadToken(email);
        String password = TWO_BYTE_CHARACTER.repeat(36);

        // when
        postConfirmation(token, password)
                .andExpect(status().isNoContent());

        // then
        postLoginFrom(clientIp, email, password)
                .andExpect(status().isOk());
    }

    @Test
    void shouldRejectATokenLongerThan100Characters() throws Exception {
        postConfirmation("a".repeat(101), NEW_PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.token").exists());
    }

    // --- helpers ---

    /** Makes every link of the account expire a minute ago. */
    private void expireTheLinksOf(String email) {
        jdbcClient.sql("""
                        UPDATE password_reset_tokens SET expires_at = now() - INTERVAL '1 minute'
                        WHERE user_id = (SELECT id FROM users WHERE email = ?)""")
                .param(email)
                .update();
    }
}
