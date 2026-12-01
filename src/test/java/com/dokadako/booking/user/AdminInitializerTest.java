package com.dokadako.booking.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@ExtendWith(MockitoExtension.class)
class AdminInitializerTest {

    private static final Instant NOW = Instant.parse("2030-06-03T10:00:00Z");
    private static final String EMAIL = "admin@example.com";
    private static final String PASSWORD = "admin-password-1";

    /** Real hashes, so "same password" and "changed hash" mean what they say; the lowest cost keeps it fast. */
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4);

    @Mock
    private UserRepository userRepository;

    /** Lets the TransactionTemplate run its callback; there is no database here. */
    @Mock
    private PlatformTransactionManager transactionManager;

    @Test
    void shouldCreateAdminWithNormalizedEmail() {
        // given
        when(userRepository.findByEmail("admin@example.com")).thenReturn(Optional.empty());

        // when
        startWith("Admin@Example.com", PASSWORD);

        // then
        User saved = savedUser();
        assertThat(saved.getEmail()).isEqualTo("admin@example.com");
        assertThat(saved.getRole()).isEqualTo(Role.ADMIN);
        assertThat(saved.getCreatedAt()).isEqualTo(NOW);
        assertThat(passwordEncoder.matches(PASSWORD, saved.getPasswordHash()))
                .as("ADMIN_PASSWORD matches the stored hash").isTrue();
    }

    @Test
    void shouldLeaveExistingAdminUnchangedWhenThePasswordIsTheSame() {
        // given
        User admin = givenStoredUser(Role.ADMIN, PASSWORD);
        String hashBefore = admin.getPasswordHash();

        // when
        startWith(EMAIL, PASSWORD);

        // then
        assertThat(admin.getPasswordHash()).as("password hash").isEqualTo(hashBefore);
        verify(userRepository, never()).save(any());
    }

    @Test
    void shouldChangeTheHashOfExistingAdminWhenThePasswordDiffers() {
        // given: the admin was created with another ADMIN_PASSWORD
        User admin = givenStoredUser(Role.ADMIN, "old-admin-password");

        // when
        startWith(EMAIL, PASSWORD);

        // then: the entity is managed, so the transaction's commit writes the change
        assertThat(passwordEncoder.matches(PASSWORD, admin.getPasswordHash()))
                .as("new ADMIN_PASSWORD matches the hash").isTrue();
        assertThat(passwordEncoder.matches("old-admin-password", admin.getPasswordHash()))
                .as("old ADMIN_PASSWORD matches the hash").isFalse();
    }

    @Test
    void shouldRefuseToStartWhenTheAdminEmailBelongsToARegularUser() {
        // given
        User user = givenStoredUser(Role.USER, "the-users-own-password");
        String hashBefore = user.getPasswordHash();

        // when / then
        assertThatThrownBy(() -> startWith(EMAIL, PASSWORD))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("ADMIN_EMAIL admin@example.com belongs to a regular user; choose another address");
        assertThat(user.getPasswordHash()).as("the user's password hash").isEqualTo(hashBefore);
    }

    @Test
    void shouldRefuseToStartWhenThePasswordIsShorterThan12Characters() {
        assertThatThrownBy(() -> startWith(EMAIL, "a".repeat(11)))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("ADMIN_PASSWORD must be at least 12 characters");
        verifyNoInteractions(userRepository);
    }

    @Test
    void shouldRefuseToStartWhenThePasswordIsLongerThan72Bytes() {
        // 37 two-byte characters = 74 bytes, more than BCrypt accepts
        assertThatThrownBy(() -> startWith(EMAIL, "ж".repeat(37)))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("ADMIN_PASSWORD must be at most 72 bytes");
        verifyNoInteractions(userRepository);
    }

    @Test
    void shouldAcceptPasswordOfExactly12Characters() {
        // given
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());

        // when
        startWith(EMAIL, "a".repeat(12));

        // then
        assertThat(savedUser().getRole()).isEqualTo(Role.ADMIN);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("blankEmailOrPassword")
    void shouldSkipWhenEmailOrPasswordIsBlank(String description, String email, String password) {
        // when
        startWith(email, password);

        // then
        verifyNoInteractions(userRepository, transactionManager);
    }

    static Stream<Arguments> blankEmailOrPassword() {
        return Stream.of(
                Arguments.of("email not set", null, PASSWORD),
                Arguments.of("email empty", "", PASSWORD),
                Arguments.of("email only spaces", "   ", PASSWORD),
                Arguments.of("password not set", EMAIL, null),
                Arguments.of("password empty", EMAIL, ""),
                Arguments.of("password only spaces", EMAIL, " ".repeat(12)));
    }

    // --- helpers ---

    /** Runs the initializer as the application does at startup, with ADMIN_EMAIL and ADMIN_PASSWORD set so. */
    private void startWith(String email, String password) {
        new AdminInitializer(new AdminProperties(email, password), userRepository, passwordEncoder,
                new TransactionTemplate(transactionManager), Clock.fixed(NOW, ZoneOffset.UTC))
                .afterSingletonsInstantiated();
    }

    /** A user stored earlier under EMAIL, with the hash of the given password. */
    private User givenStoredUser(Role role, String password) {
        User user = new User(EMAIL, passwordEncoder.encode(password), role, NOW.minus(Duration.ofDays(30)));
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user));
        return user;
    }

    private User savedUser() {
        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(saved.capture());
        return saved.getValue();
    }
}
