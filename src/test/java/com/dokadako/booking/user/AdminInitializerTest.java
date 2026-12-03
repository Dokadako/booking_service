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
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The settings themselves are checked by AdminProperties; see AdminPropertiesTest. */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class AdminInitializerTest {

    private static final Instant NOW = Instant.parse("2030-06-03T10:00:00Z");
    private static final String EMAIL = "admin@example.com";
    private static final long ADMIN_ID = 1L;
    private static final String PASSWORD = "admin-password-1";

    private static final String OTHER_ADMINS_WARNING = "Other admin accounts exist besides ADMIN_EMAIL";

    /** Real hashes, so "same password" and "changed hash" mean what they say; the lowest cost keeps it fast. */
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4);

    @Mock
    private UserRepository userRepository;

    /** Lets the TransactionTemplate run its callback; there is no database here. */
    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private ApplicationEventPublisher events;

    /**
     * The table of ADMIN_PASSWORD values applied before, empty here: no value has been applied yet. What it changes
     * is tested against PostgreSQL in AdminInitializerIntegrationTest.
     */
    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private JdbcClient appliedPasswords;

    @Test
    void shouldCreateAdminWithNormalizedEmail() {
        // given
        when(userRepository.findByEmail("admin@example.com")).thenReturn(Optional.empty());

        // when
        startWith("Admin@Example.com", PASSWORD);

        // then
        User saved = savedUser();
        assertThat(saved.getEmail()).as("email").isEqualTo("admin@example.com");
        assertThat(saved.getRole()).as("role").isEqualTo(Role.ADMIN);
        assertThat(saved.getCreatedAt()).as("created at").isEqualTo(NOW);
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
    void shouldKeepTheExistingAdminsPasswordWhenAdminPasswordDiffers(CapturedOutput output) {
        // given: the admin's password was changed since, e.g. by a reset after the old one leaked
        User admin = givenStoredUser(Role.ADMIN, "password-set-by-a-reset");
        String hashBefore = admin.getPasswordHash();

        // when
        startWith(EMAIL, PASSWORD);

        // then: overwriting it on every start would undo that reset
        assertThat(admin.getPasswordHash()).as("password hash").isEqualTo(hashBefore);
        verifyNoInteractions(events);
        assertThat(output.getOut()).as("log")
                .containsPattern("INFO.*Admin user admin@example.com has a password other than ADMIN_PASSWORD")
                .contains("To replace it, set a new ADMIN_PASSWORD with ADMIN_PASSWORD_ROTATE=true.");
    }

    @Test
    void shouldReplaceTheExistingAdminsPasswordWhenRotating() {
        // given
        User admin = givenStoredUser(Role.ADMIN, "old-admin-password");

        // when
        startRotatingTo(EMAIL, PASSWORD);

        // then: the entity is managed, so the transaction's commit writes the change
        assertThat(passwordEncoder.matches(PASSWORD, admin.getPasswordHash()))
                .as("new ADMIN_PASSWORD matches the hash").isTrue();
        assertThat(passwordEncoder.matches("old-admin-password", admin.getPasswordHash()))
                .as("old ADMIN_PASSWORD matches the hash").isFalse();
    }

    @Test
    void shouldAnnounceTheRotatedPasswordSoOpenResetLinksAreUsedUp() {
        // given
        givenStoredUser(Role.ADMIN, "old-admin-password");

        // when
        startRotatingTo(EMAIL, PASSWORD);

        // then: a link emailed before must not set the password back (see AdminInitializerIntegrationTest)
        verify(events).publishEvent(new PasswordChanged(ADMIN_ID));
    }

    @Test
    void shouldAnnounceNothingWhenRotatingToTheSamePassword() {
        // given
        givenStoredUser(Role.ADMIN, PASSWORD);

        // when
        startRotatingTo(EMAIL, PASSWORD);

        // then
        verifyNoInteractions(events);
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
    void shouldSkipWhenAdminIsNotSet() {
        // when: empty, as application.yml binds ADMIN_EMAIL and ADMIN_PASSWORD when they are not set
        startWith("", "");

        // then
        verifyNoInteractions(userRepository, transactionManager, appliedPasswords);
    }

    // --- other admins ---

    @Test
    void shouldWarnAboutOtherAdminsBesidesTheConfiguredOne(CapturedOutput output) {
        // given: ADMIN_EMAIL was changed, so the admin created with the old one is still an admin
        givenStoredUser(Role.ADMIN, PASSWORD);
        when(userRepository.findEmailsByRole(Role.ADMIN)).thenReturn(List.of(EMAIL, "old-admin@example.com"));

        // when
        startWith(EMAIL, PASSWORD);

        // then
        assertThat(output).as("log").contains(OTHER_ADMINS_WARNING + ": [old-admin@example.com]");
    }

    @Test
    void shouldNotWarnWhenTheConfiguredAdminIsTheOnlyOne(CapturedOutput output) {
        // given
        givenStoredUser(Role.ADMIN, PASSWORD);
        when(userRepository.findEmailsByRole(Role.ADMIN)).thenReturn(List.of(EMAIL));

        // when
        startWith(EMAIL, PASSWORD);

        // then
        assertThat(output).as("log").doesNotContain(OTHER_ADMINS_WARNING);
    }

    // --- helpers ---

    /** Runs the initializer as the application does at startup, with ADMIN_EMAIL and ADMIN_PASSWORD set so. */
    private void startWith(String email, String password) {
        start(new AdminProperties(email, password, false));
    }

    /** As {@link #startWith}, with ADMIN_PASSWORD_ROTATE=true as well. */
    private void startRotatingTo(String email, String password) {
        start(new AdminProperties(email, password, true));
    }

    private void start(AdminProperties settings) {
        new AdminInitializer(settings, userRepository, passwordEncoder, new TransactionTemplate(transactionManager),
                events, appliedPasswords, Clock.fixed(NOW, ZoneOffset.UTC))
                .afterSingletonsInstantiated();
    }

    /** A user stored earlier under EMAIL, with id {@link #ADMIN_ID} and the hash of the given password. */
    private User givenStoredUser(Role role, String password) {
        User user = new User(EMAIL, passwordEncoder.encode(password), role, NOW.minus(Duration.ofDays(30)));
        ReflectionTestUtils.setField(user, "id", ADMIN_ID);
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user));
        return user;
    }

    private User savedUser() {
        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(saved.capture());
        return saved.getValue();
    }
}
