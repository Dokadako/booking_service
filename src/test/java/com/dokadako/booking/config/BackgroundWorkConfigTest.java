package com.dokadako.booking.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The password reset pool: two threads and a queue of 100, so a flood of reset requests can take neither the threads
 * nor the database connections that bookings need. What does not fit is dropped and counted, with a warning at most
 * once a minute, so a flood cannot fill the log; the client has been answered 202 already either way.
 */
@ExtendWith(OutputCaptureExtension.class)
class BackgroundWorkConfigTest {

    private static final int THREADS = 2;
    private static final int QUEUE = 100;

    private ThreadPoolTaskExecutor executor;

    /** Keeps the pool's threads busy until a test lets them finish. */
    private final CountDownLatch finishBusyTasks = new CountDownLatch(1);

    @AfterEach
    void stopThePool() {
        finishBusyTasks.countDown();
        if (executor != null) {
            executor.shutdown();
        }
    }

    @Test
    void shouldDropRequestsThatFindTheQueueFull() throws Exception {
        // given: both threads busy and the queue full
        executor = startedPool(withoutTaskDecorator());
        fillThePool();
        AtomicBoolean ran = new AtomicBoolean();

        // when: one more, which must not fail the request that submits it
        assertThatCode(() -> executor.execute(() -> ran.set(true))).as("submitting").doesNotThrowAnyException();

        // then: once everything queued has run, it still has not
        finishBusyTasks.countDown();
        executor.shutdown();
        assertThat(executor.getThreadPoolExecutor().awaitTermination(10, TimeUnit.SECONDS)).as("pool finished").isTrue();
        assertThat(ran).as("the dropped request ran").isFalse();
    }

    @Test
    void shouldWarnOnceForDropsInQuickSuccession(CapturedOutput output) throws Exception {
        // given: both threads busy and the queue full
        executor = startedPool(withoutTaskDecorator());
        fillThePool();

        // when: three more, one after the other
        for (int i = 0; i < 3; i++) {
            executor.execute(() -> {
            });
        }

        // then: the first drop is reported at once; the next two are only counted, for the next warning
        assertThat(warningsIn(output)).as("warnings")
                .containsExactly("Password reset queue is full; dropped 1 reset requests since the last warning");
    }

    @Test
    void shouldNameInTheNextWarningEveryDropSinceTheLastOne(CapturedOutput output) {
        // given: three drops, the first one warned about
        BackgroundWorkConfig.CountDroppedRequests drops = new BackgroundWorkConfig.CountDroppedRequests();
        dropTimes(3, drops);

        // when: a minute later, one more. The handler reads System.currentTimeMillis, so instead of waiting a
        // minute the test moves its time for the next warning to now
        nextWarningAt(drops).set(0);
        dropTimes(1, drops);

        // then: the two counted silently and this one
        assertThat(warningsIn(output)).as("warnings").containsExactly(
                "Password reset queue is full; dropped 1 reset requests since the last warning",
                "Password reset queue is full; dropped 3 reset requests since the last warning");
    }

    @Test
    void shouldQueueAHundredRequestsWhileBothThreadsAreBusy(CapturedOutput output) throws Exception {
        // given
        executor = startedPool(withoutTaskDecorator());

        // when
        fillThePool();

        // then
        assertThat(executor.getActiveCount()).as("busy threads").isEqualTo(THREADS);
        assertThat(executor.getQueueSize()).as("queued requests").isEqualTo(QUEUE);
        assertThat(output.getOut()).as("log").doesNotContain("Password reset queue is full");
    }

    @Test
    void shouldDecorateTasksWithTheTaskDecoratorIfThereIsOne() throws Exception {
        // given: as the tests' BackgroundTasks, which counts background tasks to wait for them
        AtomicInteger decorated = new AtomicInteger();
        TaskDecorator counting = task -> {
            decorated.incrementAndGet();
            return task;
        };
        executor = startedPool(withTaskDecorator(counting));
        CountDownLatch ran = new CountDownLatch(1);

        // when
        executor.execute(ran::countDown);

        // then
        assertThat(ran.await(10, TimeUnit.SECONDS)).as("task ran").isTrue();
        assertThat(decorated).as("tasks decorated").hasValue(1);
    }

    // --- helpers ---

    private static ThreadPoolTaskExecutor startedPool(StaticListableBeanFactory beans) {
        ThreadPoolTaskExecutor pool = new BackgroundWorkConfig()
                .passwordResetExecutor(beans.getBeanProvider(TaskDecorator.class));
        pool.initialize();
        return pool;
    }

    private static StaticListableBeanFactory withoutTaskDecorator() {
        return new StaticListableBeanFactory();
    }

    private static StaticListableBeanFactory withTaskDecorator(TaskDecorator decorator) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("taskDecorator", decorator);
        return beans;
    }

    private static void dropTimes(int times, BackgroundWorkConfig.CountDroppedRequests drops) {
        for (int i = 0; i < times; i++) {
            drops.rejectedExecution(() -> {
            }, null);
        }
    }

    /** The handler's private time for its next warning, in the milliseconds of System.currentTimeMillis. */
    private static AtomicLong nextWarningAt(BackgroundWorkConfig.CountDroppedRequests drops) {
        return (AtomicLong) ReflectionTestUtils.getField(drops, "nextLogAtMillis");
    }

    /** The messages of the warnings about dropped requests, in order. */
    private static List<String> warningsIn(CapturedOutput output) {
        return output.getOut().lines()
                .filter(line -> line.contains("WARN") && line.contains("Password reset queue is full"))
                .map(line -> line.substring(line.indexOf("Password reset queue is full")))
                .toList();
    }

    /** Two tasks that keep both threads busy, and a hundred more that wait in the queue. */
    private void fillThePool() throws InterruptedException {
        CountDownLatch bothBusy = new CountDownLatch(THREADS);
        for (int i = 0; i < THREADS; i++) {
            executor.execute(() -> {
                bothBusy.countDown();
                awaitUninterruptibly(finishBusyTasks);
            });
        }
        assertThat(bothBusy.await(10, TimeUnit.SECONDS)).as("both threads busy").isTrue();
        for (int i = 0; i < QUEUE; i++) {
            executor.execute(() -> {
            });
        }
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
