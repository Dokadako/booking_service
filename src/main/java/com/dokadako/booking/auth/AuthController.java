package com.dokadako.booking.auth;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/auth")
@SecurityRequirements // public endpoints: no bearer token in the API docs
class AuthController {

    private final AuthService authService;
    private final PasswordResetService passwordResetService;
    private final ResetRequestLimiter resetRequestLimiter;

    AuthController(AuthService authService, PasswordResetService passwordResetService,
                   ResetRequestLimiter resetRequestLimiter) {
        this.authService = authService;
        this.passwordResetService = passwordResetService;
        this.resetRequestLimiter = resetRequestLimiter;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    AuthDtos.TokenResponse register(@Valid @RequestBody AuthDtos.RegisterRequest request) {
        return authService.register(request);
    }

    /** The client's IP comes from the connection, or from X-Forwarded-For behind a trusted proxy (application.yml). */
    @PostMapping("/login")
    AuthDtos.TokenResponse login(@Valid @RequestBody AuthDtos.LoginRequest request, HttpServletRequest http) {
        return authService.login(request, http.getRemoteAddr());
    }

    /**
     * Always 202 with the same text, so the answer does not reveal whether the email is registered. Requests over
     * the per-IP rate limit are answered the same way but not processed.
     */
    @PostMapping("/password-reset")
    @ResponseStatus(HttpStatus.ACCEPTED)
    AuthDtos.MessageResponse requestPasswordReset(@Valid @RequestBody AuthDtos.PasswordResetRequest request,
                                                  HttpServletRequest http) {
        if (resetRequestLimiter.tryAcquire(http.getRemoteAddr())) {
            passwordResetService.requestReset(request.email(), http.getRemoteAddr());
        }
        return new AuthDtos.MessageResponse(
                "If an account exists for this email, we have sent it a link to reset the password.");
    }

    @PostMapping("/password-reset/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void confirmPasswordReset(@Valid @RequestBody AuthDtos.PasswordResetConfirmation request) {
        passwordResetService.confirm(request.token(), request.newPassword());
    }
}
