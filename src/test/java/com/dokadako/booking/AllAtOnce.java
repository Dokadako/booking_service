package com.dokadako.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Runs an action several times at the same moment, for tests of what must hold under concurrency: every run gets a
 * thread of its own, and all of them wait at a starting line until the last one is ready.
 */
public final class AllAtOnce {

    private static final long SECONDS_TO_FINISH = 10;

    private AllAtOnce() {
    }

    /**
     * Runs the action this many times at once and returns the results in the order the runs were started, e.g.
     * {@code AllAtOnce.run(10, () -> outcomeOf(login).status())}.
     */
    public static <T> List<T> run(int times, Callable<T> action) throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(times);
        try {
            CountDownLatch ready = new CountDownLatch(times);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<T>> runs = new ArrayList<>();
            for (int i = 0; i < times; i++) {
                runs.add(threads.submit(() -> {
                    ready.countDown();
                    go.await();
                    return action.call();
                }));
            }
            assertThat(ready.await(SECONDS_TO_FINISH, TimeUnit.SECONDS)).as("all threads at the starting line").isTrue();
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> run : runs) {
                results.add(run.get(SECONDS_TO_FINISH, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            threads.shutdownNow();
        }
    }
}
