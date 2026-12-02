package com.dokadako.booking;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.boot.test.context.TestComponent;
import org.springframework.core.task.TaskDecorator;

/**
 * Counts the tasks the application runs in the background ({@code @Async}, e.g. PasswordResetService.request), so
 * a test can wait until all of them have finished. Spring Boot hands a TaskDecorator bean to its task executor, which
 * calls it on the thread that submits the task: a request's background task is counted before the request has been
 * answered, so once this count is back to zero its work is done, email included.
 */
@TestComponent
public class BackgroundTasks implements TaskDecorator {

    /** Far more than any task here takes; a task waiting for a lock gives up after lock_timeout (2 s) anyway. */
    private static final Duration FINISHED_WITHIN = Duration.ofSeconds(10);

    private final AtomicInteger unfinished = new AtomicInteger();

    @Override
    public Runnable decorate(Runnable task) {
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
