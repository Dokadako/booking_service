package com.dokadako.booking.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * The password reset pool: two threads and a queue of 100, so a flood of reset requests can take neither the threads
 * nor the database connections that bookings need. What does not fit is dropped with a warning; the client has been
 * answered 202 already either way.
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
    void shouldDropARequestThatFindsTheQueueFullWithAWarning(CapturedOutput output) throws Exception {
        // given: both threads busy and the queue full
        executor = startedPool(withoutTaskDecorator());
        fillThePool();
        AtomicBoolean dropped = new AtomicBoolean(true);

        // when: one more, which must not fail the request that submits it
        assertThatCode(() -> executor.execute(() -> dropped.set(false))).as("submitting").doesNotThrowAnyException();

        // then
        assertThat(output.getOut()).as("log")
                .containsPattern("WARN.*Password reset queue is full; a reset request was dropped");
        finishBusyTasks.countDown();
        executor.shutdown();
        assertThat(executor.getThreadPoolExecutor().awaitTermination(10, TimeUnit.SECONDS)).as("pool finished").isTrue();
        assertThat(dropped).as("the last request was dropped, never run").isTrue();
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
