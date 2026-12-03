package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.dokadako.booking.user.Role;
import com.dokadako.booking.user.User;
import com.dokadako.booking.user.UserRepository;

/**
 * What the integration tests cannot pin down exactly: the hour the caps look back over, the order of the locks and
 * the IP key used for both. With a fixed clock; the caps end to end, the stored hash and the link's validity are in
 * PasswordResetRequestIntegrationTest.
 */
@ExtendWith(MockitoExtension.class)
class PasswordResetLinksTest {

    private static final Instant NOW = Instant.parse("2030-06-03T10:00:00Z");
    private static final Instant AN_HOUR_AGO = NOW.minus(Duration.ofHours(1));
    private static final Duration TTL = Duration.ofMinutes(10);

    private static final long USER_ID = 7L;
    private static final String EMAIL = "user@test.local";
    /** The key of the requesting IP, as PasswordResetService makes it. */
    private static final ClientIpKey CLIENT_IP = new ClientIpKey("203.0.113.7");

    @Mock
    private UserRepository userRepository;

    @Mock
    private PasswordResetTokenRepository tokenRepository;

    @Mock
    private AdvisoryLocks locks;

    private PasswordResetLinks links;

    @BeforeEach
    void setUp() {
        links = new PasswordResetLinks(userRepository, tokenRepository, locks,
                new PasswordResetProperties("https://booking.example/reset-password", TTL, "no-reply@booking.example"),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void shouldCreateNothingForAnUnknownEmail() {
        // given
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());

        // when
        Optional<NewResetLink> link = links.createIfAllowed(EMAIL, CLIENT_IP);

        // then
        assertThat(link).as("link").isEmpty();
        verifyNoInteractions(tokenRepository);
    }

    @Test
    void shouldLockTheIpThenTheAccountBeforeCounting() {
        // given
        givenTheAccount();
        givenEmailsInTheLastHour(0, 0);

        // when
        links.createIfAllowed(EMAIL, CLIENT_IP);

        // then: always in this order, so two requests can never wait for each other
        InOrder order = inOrder(locks, tokenRepository);
        order.verify(locks).lock(AdvisoryLocks.Kind.RESET_IP, CLIENT_IP.value());
        order.verify(locks).lock(AdvisoryLocks.Kind.RESET_ACCOUNT, Long.toString(USER_ID));
        order.verify(tokenRepository).countByUserIdAndCreatedAtAfter(USER_ID, AN_HOUR_AGO);
    }

    @Test
    void shouldCountTheEmailsOfExactlyTheLastHour() {
        // given
        givenTheAccount();
        givenEmailsInTheLastHour(0, 0);

        // when
        links.createIfAllowed(EMAIL, CLIENT_IP);

        // then
        verify(tokenRepository).countByUserIdAndCreatedAtAfter(USER_ID, AN_HOUR_AGO);
        verify(tokenRepository).countByRequestedFromIpAndCreatedAtAfter(CLIENT_IP.value(), AN_HOUR_AGO);
    }

    @Test
    void shouldReturnTheNewTokenWithTheAccountToEmail() {
        // given
        givenTheAccount();
        givenEmailsInTheLastHour(0, 0);

        // when
        NewResetLink link = links.createIfAllowed("  User@Test.LOCAL ", CLIENT_IP).orElseThrow();

        // then: emailed to the address as registered
        assertThat(link.token()).as("token").matches("[A-Za-z0-9_-]{43}");
        assertThat(link.userId()).as("user id").isEqualTo(USER_ID);
        assertThat(link.email()).as("email").isEqualTo(EMAIL);
        verify(tokenRepository).save(any());
    }

    @Test
    void shouldUseTheIpsKeyForTheLockTheCapAndTheStoredLink() {
        // given: an IPv6 client, counted by its /64
        givenTheAccount();
        givenEmailsInTheLastHour(0, 0);
        ClientIpKey network = ClientIps.key("2001:db8:a:b::1");

        // when
        links.createIfAllowed(EMAIL, network);

        // then: the same key for all three, so that a completed reset unblocks what it counted
        verify(locks).lock(AdvisoryLocks.Kind.RESET_IP, network.value());
        verify(tokenRepository).countByRequestedFromIpAndCreatedAtAfter(network.value(), AN_HOUR_AGO);
        assertThat(storedLink().getRequestedFromIp()).as("stored IP").isEqualTo(network);
    }

    @Test
    void shouldCreateTheThirdLinkOfTheHourForAnAccount() {
        // given
        givenTheAccount();
        givenEmailsInTheLastHour(2, 0);

        // when / then
        assertThat(links.createIfAllowed(EMAIL, CLIENT_IP)).as("link").isPresent();
    }

    @Test
    void shouldCreateNoFourthLinkOfTheHourForAnAccount() {
        // given
        givenTheAccount();
        givenEmailsInTheLastHour(3, 0);

        // when / then
        assertThat(links.createIfAllowed(EMAIL, CLIENT_IP)).as("link").isEmpty();
        verify(tokenRepository, never()).save(any());
    }

    @Test
    void shouldCreateTheTenthLinkOfTheHourFromAnIp() {
        // given
        givenTheAccount();
        givenEmailsInTheLastHour(0, 9);

        // when / then
        assertThat(links.createIfAllowed(EMAIL, CLIENT_IP)).as("link").isPresent();
    }

    @Test
    void shouldCreateNoEleventhLinkOfTheHourFromAnIp() {
        // given
        givenTheAccount();
        givenEmailsInTheLastHour(0, 10);

        // when / then
        assertThat(links.createIfAllowed(EMAIL, CLIENT_IP)).as("link").isEmpty();
        verify(tokenRepository, never()).save(any());
    }

    // --- helpers ---

    private void givenTheAccount() {
        User user = new User(EMAIL, "{bcrypt}hash", Role.USER, NOW.minus(Duration.ofDays(30)));
        ReflectionTestUtils.setField(user, "id", USER_ID);
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user));
    }

    /** Links created in the last hour for the account, and requested from the IP. */
    private void givenEmailsInTheLastHour(long forTheAccount, long fromTheIp) {
        // lenient: with the account's cap reached, the IP's emails are not counted at all
        lenient().when(tokenRepository.countByUserIdAndCreatedAtAfter(anyLong(), any())).thenReturn(forTheAccount);
        lenient().when(tokenRepository.countByRequestedFromIpAndCreatedAtAfter(anyString(), any())).thenReturn(fromTheIp);
    }

    private PasswordResetToken storedLink() {
        ArgumentCaptor<PasswordResetToken> stored = ArgumentCaptor.forClass(PasswordResetToken.class);
        verify(tokenRepository).save(stored.capture());
        return stored.getValue();
    }
}
