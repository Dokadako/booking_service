package com.dokadako.booking;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.concurrent.RunnableScheduledFuture;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.boot.test.context.TestComponent;
import org.springframework.core.task.TaskDecorator;

/**
 * Counts the tasks the application runs in the background ({@code @Async}), so a test can wait until all of them have
 * finished. Two executors run them, and both take a TaskDecorator bean:
 * <ul>
 *   <li>BackgroundWorkConfig's password reset pool, which runs PasswordResetWorker.process;</li>
 *   <li>Spring Boot's default executor, kept next to it by {@code spring.task.execution.mode: force}, for any
 *       other {@code @Async} work.</li>
 * </ul>
 * Both call the decorator on the thread that submits the task: a request's background task is counted before the
 * request has been answered, so once this count is back to zero its work is done, email included. A task the reset
 * pool drops because its queue is full would stay counted; no test here fills that queue of 100.
 */
@TestComponent
public class BackgroundTasks implements TaskDecorator {

    /** Far more than any task here takes; a task waiting for a lock gives up after lock_timeout (2 s) anyway. */
    private static final Duration FINISHED_WITHIN = Duration.ofSeconds(10);

    private final AtomicInteger unfinished = new AtomicInteger();

    @Override
    public Runnable decorate(Runnable task) {
        if (task instanceof RunnableScheduledFuture<?>) {
            // Spring Boot's task scheduler takes this decorator too. A scheduled job, such as the daily
            // LoginDataCleanup, waits for its time, not for a request: counting it would keep this count above zero
            // until the job runs.
            return task;
        }
        unfinished.incrementAndGet();
        return () -> {
            try {
                task.run();
            } finally {
                unfinished.decrementAndGet();
            }
        };
    }

    /** Background tasks submitted and not yet finished, by any test. */
    public int unfinished() {
        return unfinished.get();
    }

    /** Waits until every background task submitted so far has finished. */
    public void awaitAllFinished() {
        await("all background tasks finished").atMost(FINISHED_WITHIN).until(() -> unfinished.get() == 0);
    }
}
