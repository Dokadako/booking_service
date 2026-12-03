package com.dokadako.booking.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * Reset requests and confirmations that arrive at the same moment. To make them meet for sure, another transaction
 * holds a lock they need until all of them wait for it (see sendBothBehind in AbstractIntegrationTest). The locks
 * held are rows, never the application's own advisory locks, so without those advisory locks the requests would
 * still meet and the tests would fail.
 * <p>
 * Reset requests are processed on a pool of two threads, so at most two of them can meet.
 */
class PasswordResetRaceIntegrationTest extends AbstractPasswordResetIntegrationTest {

    private static final String SERVICE_UNAVAILABLE = HttpStatus.SERVICE_UNAVAILABLE.toString();

    /** Both threads of the reset pool must be free for the two requests of a test. */
    @BeforeEach
    void finishResetsOfEarlierTests() {
        awaitBackgroundTasksFinished();
    }

    // --- confirming ---

    @Test
    void shouldAcceptOnlyOneOfTwoConfirmationsOfOneLinkSentAtOnce() throws Exception {
        // given: a link submitted twice at once, e.g. by a double click, with different passwords
        String email = registerNewUser();
        String token = requestResetAndReadToken(email);
        Request first = () -> postConfirmation(token, "first-new-password");
        Request second = () -> postConfirmation(token, "second-new-password");

        // when: both wait for a lock the link's row holds, before either can go on
        Outcomes outcomes = sendBothBehind(lockTheLinksInOpenTransaction(token), first, second);

        // then: the first sets its password; the second then finds the link used
        assertThat(outcomes.statuses()).as("answers, in the order sent").containsExactly(NO_CONTENT, BAD_REQUEST);
        assertThat(outcomes.second().detail()).as("second answer").isEqualTo(PasswordResetService.INVALID_LINK);
        postLoginFrom(clientIp, email, "first-new-password")
                .andExpect(status().isOk());
    }

    @Test
    void shouldConfirmOneOfTwoLinksOfAnAccountSentAtOnceWithoutADeadlock() throws Exception {
        // given: two emails of one account, each link opened at the same moment
        String email = registerNewUser();
        String firstLink = requestResetAndReadToken(email);
        String secondLink = requestResetAndReadToken(email);
        Request first = () -> postConfirmation(firstLink, "first-new-password");
        Request second = () -> postConfirmation(secondLink, "second-new-password");

        // when: both wait for the links' rows. Using a link also uses up the account's other open links, so if each
        // locked its own link first, each would then wait for the other's: PostgreSQL would end one of them as a
        // deadlock, answered 503
        Outcomes outcomes = sendBothBehind(lockTheLinksInOpenTransaction(firstLink, secondLink), first, second);

        // then: they took turns; the second then found its link used up by the first
        assertThat(outcomes.statuses()).as("answers, in the order sent")
                .doesNotContain(SERVICE_UNAVAILABLE)
                .containsExactly(NO_CONTENT, BAD_REQUEST);
        postLoginFrom(clientIp, email, "first-new-password")
                .andExpect(status().isOk());
    }

    // --- requesting ---

    @Test
    void shouldEmailAnAccountAtMostThreeTimesAnHourEvenWhenRequestsArriveAtOnce() throws Exception {
        // given: two links already emailed to the account
        String email = registerNewUser();
        requestResetAndReadToken(email);
        requestResetAndReadToken(email);

        // when: two more requests at once, from two other IPs, so that only the account has them in common. Another
        // transaction holds the account's row until both wait
        List<Future<Outcome>> requests = new ArrayList<>();
        try (OpenTransaction accountHeld = lockTheAccountsInOpenTransaction(List.of(email))) {
            for (String ip : List.of(uniqueClientIp(), uniqueClientIp())) {
                requests.add(sendInBackground(() -> postPasswordResetFrom(ip, email)));
            }
            awaitConnectionsWaitingForALock("both requests wait", 2);
        }

        // then: both answered as always; once processed, they were counted one after the other: only one more link
        assertAllAccepted(requests);
        awaitBackgroundTasksFinished();
        assertThat(linksStoredFor(email)).as("links stored for the account").isEqualTo(3);
        assertThat(MAILPIT.emailsTo(email)).as("emails to the account").hasSize(3);
    }

    @Test
    void shouldEmailAtMostTenTimesAnHourForRequestsFromOneIpEvenWhenTheyArriveAtOnce() throws Exception {
        // given: nine links requested from this test's IP in the last hour, and two other accounts
        storeLinksRequestedFrom(clientIp, 9);
        List<String> twoAccounts = List.of(registerNewUser(), registerNewUser());

        // when: a request for each at once, from this IP, so that only the IP is in common. Another transaction
        // holds both accounts' rows until both wait
        List<Future<Outcome>> requests = new ArrayList<>();
        try (OpenTransaction accountsHeld = lockTheAccountsInOpenTransaction(twoAccounts)) {
            for (String email : twoAccounts) {
                requests.add(sendInBackground(() -> postPasswordReset(email)));
            }
            awaitConnectionsWaitingForALock("both requests wait", 2);
        }

        // then: both answered as always; once processed, they were counted one after the other: only one more link
        assertAllAccepted(requests);
        awaitBackgroundTasksFinished();
        assertThat(linksRequestedFrom(clientIp)).as("links requested from the IP").isEqualTo(10);
        assertThat(twoAccounts.stream().mapToInt(email -> MAILPIT.emailsTo(email).size()).sum())
                .as("emails to the two accounts").isEqualTo(1);
    }

    // --- helpers ---

    private static void assertAllAccepted(List<Future<Outcome>> requests) throws Exception {
        for (Future<Outcome> request : requests) {
            assertThat(request.get(10, TimeUnit.SECONDS).status()).as("answer").isEqualTo(ACCEPTED);
        }
    }
}
