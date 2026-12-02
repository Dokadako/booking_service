package com.dokadako.booking.auth;

import com.dokadako.booking.common.MaxUtf8Bytes;
import com.dokadako.booking.user.Passwords;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

final class AuthDtos {

    private AuthDtos() {
    }

    record RegisterRequest(
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank @Size(min = 8) @MaxUtf8Bytes(Passwords.MAX_BYTES) String password) {
    }

    /**
     * Login limits only cap the request size: they do not reveal the password policy, and a password over
     * 72 bytes is rejected as wrong in AuthService.
     */
    record LoginRequest(
            @NotBlank @Size(max = 255) String email,
            @NotBlank @Size(max = 255) String password) {
    }

    record TokenResponse(String accessToken, String tokenType, long expiresIn) {
    }

    record PasswordResetRequest(
            @NotBlank @Email @Size(max = 255) String email) {
    }

    /** The token from the emailed link (43 characters) and the new password, with the same rules as registration. */
    record PasswordResetConfirmation(
            @NotBlank @Size(max = 100) String token,
            @NotBlank @Size(min = 8) @MaxUtf8Bytes(Passwords.MAX_BYTES) String newPassword) {
    }

    record MessageResponse(String message) {
    }
}
