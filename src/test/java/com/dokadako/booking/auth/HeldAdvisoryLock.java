package com.dokadako.booking.auth;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.springframework.transaction.support.TransactionTemplate;

/**
 * One of the application's advisory locks, taken by {@link AdvisoryLocks} itself, so with the same kind and the same
 * key, and held in a transaction on a thread of its own until closed. Requests that need that lock wait meanwhile.
 * <pre>{@code
 * try (HeldAdvisoryLock held = HeldAdvisoryLock.take(locks, transactions, Kind.RESET_IP, ClientIps.key(ip).value())) {
 *     ... requests now wait for the lock ...
 * }   // released: they go on
 * }</pre>
 */
final class HeldAdvisoryLock implements AutoCloseable {

    private static final long SECONDS_TO_TAKE_OR_RELEASE = 5;

    private final ExecutorService holder = Executors.newSingleThreadExecutor();
    private final CountDownLatch taken = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final Future<?> transaction;

    private HeldAdvisoryLock(AdvisoryLocks locks, TransactionTemplate transactions, AdvisoryLocks.Kind kind,
                             String key) {
        transaction = holder.submit(() -> transactions.executeWithoutResult(status -> {
            locks.lock(kind, key);
            taken.countDown();
            awaitRelease();
            status.setRollbackOnly();
        }));
    }

    static HeldAdvisoryLock take(AdvisoryLocks locks, TransactionTemplate transactions, AdvisoryLocks.Kind kind,
                                 String key) throws Exception {
        HeldAdvisoryLock held = new HeldAdvisoryLock(locks, transactions, kind, key);
        if (!held.taken.await(SECONDS_TO_TAKE_OR_RELEASE, TimeUnit.SECONDS)) {
            held.close();
            throw new IllegalStateException("Could not take the advisory lock " + kind + " " + key);
        }
        return held;
    }

    /** Ends the transaction, which releases the lock. */
    @Override
    public void close() throws Exception {
        release.countDown();
        try {
            transaction.get(SECONDS_TO_TAKE_OR_RELEASE, TimeUnit.SECONDS);
        } finally {
            holder.shutdownNow();
        }
    }

    private void awaitRelease() {
        try {
            release.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
