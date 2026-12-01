package com.dokadako.booking.auth;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.dokadako.booking.common.ConflictException;
import com.dokadako.booking.user.Emails;
import com.dokadako.booking.user.Passwords;
import com.dokadako.booking.user.Role;
import com.dokadako.booking.user.User;
import com.dokadako.booking.user.UserRepository;

@Service
class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final Clock clock;
    private final String dummyPasswordHash;

    AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder,
                TokenService tokenService, Clock clock) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.clock = clock;
        // Made by the same encoder as real hashes, so checking it takes the same time (same algorithm and cost).
        this.dummyPasswordHash = passwordEncoder.encode("not-a-real-password");
    }

    @Transactional
    AuthDtos.TokenResponse register(AuthDtos.RegisterRequest request) {
        String email = Emails.normalize(request.email());
        if (userRepository.existsByEmail(email)) {
            throw new ConflictException("Email is already registered");
        }
        User user = userRepository.save(new User(email, passwordEncoder.encode(request.password()),
                Role.USER, Instant.now(clock)));
        return tokenService.issue(user);
    }

    /** Not transactional: no database connection is held while BCrypt runs (about 0.1 s per attempt). */
    AuthDtos.TokenResponse login(AuthDtos.LoginRequest request) {
        // No stored password is longer (see Passwords), and BCrypt would ignore the extra bytes.
        // Rejected before any lookup, so it takes the same time whether or not the email exists.
        if (!Passwords.fitsBCrypt(request.password())) {
            throw new BadCredentialsException("Invalid email or password");
        }
        Optional<User> user = userRepository.findByEmail(Emails.normalize(request.email()));
        // Check a password even for an unknown email, so the response time does not reveal which emails exist.
        String passwordHash = user.map(User::getPasswordHash).orElse(dummyPasswordHash);
        boolean passwordMatches = passwordEncoder.matches(request.password(), passwordHash);
        if (user.isEmpty() || !passwordMatches) {
            throw new BadCredentialsException("Invalid email or password");
        }
        return tokenService.issue(user.get());
    }
}
