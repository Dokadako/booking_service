package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.dokadako.booking.common.TooManyRequestsException;
import com.dokadako.booking.user.Role;
import com.dokadako.booking.user.User;
import com.dokadako.booking.user.UserRepository;

/**
 * Login must not reveal which emails are registered: an unknown email costs a password check like a known one
 * and fails with the same error as a wrong password. Response times are not measured here, because such a test
 * would be flaky; it is enough that both paths call the encoder, with hashes of the same algorithm and cost.
 * Every failed login is counted against the client's address, and a blocked address is refused first.
 */
@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    private static final Instant NOW = Instant.parse("2030-06-03T10:00:00Z");

    /** What the mocked encoder returns for every encode, so also for the hash the service makes at startup. */
    private static final String DUMMY_PASSWORD_HASH = "{bcrypt}dummy-hash";
    private static final String USERS_PASSWORD_HASH = "{bcrypt}users-hash";

    private static final String KNOWN_EMAIL = "user@test.local";
    private static final String UNKNOWN_EMAIL = "nobody@test.local";
    private static final String PASSWORD = "password123";

    /** The message clients see, spelled out here so that changing it is a deliberate decision. */
    private static final String INVALID_CREDENTIALS = "Invalid email or password";

    /** The address the login comes from, as the controller reads it from the connection. */
    private static final String CLIENT_ADDRESS = "203.0.113.7";

    @Mock
    private UserRepository userRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private TokenService tokenService;

    /** Counts failed logins per address in the database; see LoginThrottleIntegrationTest. */
    @Mock
    private LoginThrottle loginThrottle;

    private AuthService authService;

    @BeforeEach
    void setUp() {
        when(passwordEncoder.encode(anyString())).thenReturn(DUMMY_PASSWORD_HASH);
        authService = new AuthService(userRepository, passwordEncoder, tokenService, loginThrottle,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void shouldCheckThePasswordAgainstTheDummyHashWhenTheEmailIsUnknown() {
        // given
        givenNoUserWith(UNKNOWN_EMAIL);

        // when / then
        assertThatThrownBy(() -> logIn(UNKNOWN_EMAIL, PASSWORD))
                .isExactlyInstanceOf(BadCredentialsException.class);
        // the same costly check as for a known email, so the response takes as long
        verify(passwordEncoder).matches(PASSWORD, DUMMY_PASSWORD_HASH);
    }

    @Test
    void shouldRejectUnknownEmailAndWrongPasswordWithTheSameError() {
        // given: a registered user, and passwords that match no hash
        givenNoUserWith(UNKNOWN_EMAIL);
        givenUserWith(KNOWN_EMAIL);
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(false);

        // when
        Throwable unknownEmail = catchThrowable(() -> logIn(UNKNOWN_EMAIL, PASSWORD));
        Throwable wrongPassword = catchThrowable(() -> logIn(KNOWN_EMAIL, "wrong-password"));

        // then
        assertThat(unknownEmail).as("unknown email")
                .isExactlyInstanceOf(BadCredentialsException.class)
                .hasMessage(INVALID_CREDENTIALS);
        assertThat(wrongPassword).as("wrong password")
                .isExactlyInstanceOf(BadCredentialsException.class)
                .hasMessage(INVALID_CREDENTIALS);
    }

    @Test
    void shouldRejectUnknownEmailEvenWhenThePasswordMatchesTheDummyHash() {
        // given: someone guessed the password the dummy hash was made from
        givenNoUserWith(UNKNOWN_EMAIL);
        when(passwordEncoder.matches(PASSWORD, DUMMY_PASSWORD_HASH)).thenReturn(true);

        // when / then
        assertThatThrownBy(() -> logIn(UNKNOWN_EMAIL, PASSWORD))
                .isExactlyInstanceOf(BadCredentialsException.class)
                .hasMessage(INVALID_CREDENTIALS);
        verify(tokenService, never()).issue(any());
    }

    @Test
    void shouldMakeTheDummyHashWithTheSameAlgorithmAndCostAsRealHashes() {
        // given: the application's encoder instead of the mock, and a hash as registration stores it
        PasswordEncoder applicationsEncoder = spy(PasswordEncoderFactories.createDelegatingPasswordEncoder());
        AuthService service = new AuthService(userRepository, applicationsEncoder, tokenService, loginThrottle,
                Clock.fixed(NOW, ZoneOffset.UTC));
        String realHash = applicationsEncoder.encode(PASSWORD);
        givenNoUserWith(UNKNOWN_EMAIL);

        // when
        catchThrowable(() -> service.login(loginRequest(UNKNOWN_EMAIL, PASSWORD), CLIENT_ADDRESS));

        // then: checking the dummy hash takes as long as checking a real one, e.g. both "{bcrypt}$2a$10$..."
        assertThat(algorithmAndCost(hashCheckedBy(applicationsEncoder))).isEqualTo(algorithmAndCost(realHash));
    }

    @Test
    void shouldRejectPasswordOfMoreThan72BytesBeforeLookingUpTheEmail() {
        // given: no stored password is longer, and BCrypt would ignore everything after byte 72
        String tooLong = "a".repeat(73);

        // when / then
        assertThatThrownBy(() -> logIn(KNOWN_EMAIL, tooLong))
                .isExactlyInstanceOf(BadCredentialsException.class)
                .hasMessage(INVALID_CREDENTIALS);
        // before the lookup, so the answer takes as long whether or not the email exists
        verifyNoInteractions(userRepository);
        verify(passwordEncoder, never()).matches(any(), any());
    }

    @Test
    void shouldIssueTokenWhenThePasswordMatches() {
        // given
        User user = givenUserWith(KNOWN_EMAIL);
        when(passwordEncoder.matches(PASSWORD, USERS_PASSWORD_HASH)).thenReturn(true);
        AuthDtos.TokenResponse issued = new AuthDtos.TokenResponse("token", "Bearer", 900);
        when(tokenService.issue(user)).thenReturn(issued);

        // when
        AuthDtos.TokenResponse response = logIn(KNOWN_EMAIL, PASSWORD);

        // then
        assertThat(response).isSameAs(issued);
    }

    // --- failed logins per client address ---

    @Test
    void shouldRefuseABlockedAddressWithoutCheckingThePassword() {
        // given: the address has failed 5 times
        doThrow(new TooManyRequestsException(LoginThrottle.BLOCKED)).when(loginThrottle).checkNotBlocked(CLIENT_ADDRESS);

        // when / then: refused even before the user is looked up
        assertThatThrownBy(() -> logIn(KNOWN_EMAIL, PASSWORD))
                .isExactlyInstanceOf(TooManyRequestsException.class)
                .hasMessage(LoginThrottle.BLOCKED);
        // BCrypt never runs, so guessing on costs the server no CPU; and the refusal is not counted as a failure
        verify(passwordEncoder, never()).matches(any(), any());
        verifyNoInteractions(userRepository, tokenService);
        verify(loginThrottle, never()).recordFailure(any());
    }

    @Test
    void shouldCountAWrongPasswordAsAFailureOfTheClientsAddress() {
        // given
        givenUserWith(KNOWN_EMAIL);
        when(passwordEncoder.matches("wrong-password", USERS_PASSWORD_HASH)).thenReturn(false);

        // when
        Throwable failure = catchThrowable(() -> logIn(KNOWN_EMAIL, "wrong-password"));

        // then
        assertThat(failure).isExactlyInstanceOf(BadCredentialsException.class);
        verify(loginThrottle).recordFailure(CLIENT_ADDRESS);
        verify(loginThrottle, never()).clearFailures(any());
    }

    @Test
    void shouldCountAnUnknownEmailAsAFailureOfTheClientsAddress() {
        // given
        givenNoUserWith(UNKNOWN_EMAIL);

        // when
        Throwable failure = catchThrowable(() -> logIn(UNKNOWN_EMAIL, PASSWORD));

        // then: guessing emails counts as much as guessing passwords
        assertThat(failure).isExactlyInstanceOf(BadCredentialsException.class);
        verify(loginThrottle).recordFailure(CLIENT_ADDRESS);
    }

    @Test
    void shouldCountAPasswordOfMoreThan72BytesAsAFailureOfTheClientsAddress() {
        // given: rejected without a lookup or a password check (see the test above), but still a failed login
        String tooLong = "a".repeat(73);

        // when
        Throwable failure = catchThrowable(() -> logIn(KNOWN_EMAIL, tooLong));

        // then
        assertThat(failure).isExactlyInstanceOf(BadCredentialsException.class);
        verify(loginThrottle).recordFailure(CLIENT_ADDRESS);
    }

    @Test
    void shouldClearTheFailuresOfTheClientsAddressAfterTheRightPassword() {
        // given
        givenUserWith(KNOWN_EMAIL);
        when(passwordEncoder.matches(PASSWORD, USERS_PASSWORD_HASH)).thenReturn(true);

        // when
        logIn(KNOWN_EMAIL, PASSWORD);

        // then
        verify(loginThrottle).clearFailures(CLIENT_ADDRESS);
        verify(loginThrottle, never()).recordFailure(any());
    }

    // --- helpers ---

    /** Logs in from {@link #CLIENT_ADDRESS}. */
    private AuthDtos.TokenResponse logIn(String email, String password) {
        return authService.login(loginRequest(email, password), CLIENT_ADDRESS);
    }

    private void givenNoUserWith(String email) {
        when(userRepository.findByEmail(email)).thenReturn(Optional.empty());
    }

    private User givenUserWith(String email) {
        User user = new User(email, USERS_PASSWORD_HASH, Role.USER, NOW);
        when(userRepository.findByEmail(email)).thenReturn(Optional.of(user));
        return user;
    }

    private static AuthDtos.LoginRequest loginRequest(String email, String password) {
        return new AuthDtos.LoginRequest(email, password);
    }

    /** The hash the encoder checked a password against. */
    private static String hashCheckedBy(PasswordEncoder encoder) {
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(encoder).matches(any(), hash.capture());
        return hash.getValue();
    }

    /** "{bcrypt}$2a$10$" of "{bcrypt}$2a$10$<salt and hash>": the encoder's id, BCrypt's version and the cost. */
    private static String algorithmAndCost(String hash) {
        return hash.substring(0, hash.lastIndexOf('$') + 1);
    }
}
