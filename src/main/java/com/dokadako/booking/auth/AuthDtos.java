package com.dokadako.booking.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

final class AuthDtos {

    private AuthDtos() {
    }

    record RegisterRequest(
            @NotBlank @Email @Size(max = 255) String email,
            @NotBlank @Size(min = 8, max = 72) String password) {
    }

    record LoginRequest(
            @NotBlank @Size(max = 255) String email,
            @NotBlank @Size(max = 255) String password) {
    }

    record TokenResponse(String accessToken, String tokenType, long expiresIn) {
    }
}
