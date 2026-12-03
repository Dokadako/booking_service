package com.dokadako.booking.config;

import java.time.Duration;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** Work that runs outside a request: {@code @Async} methods and {@code @Scheduled} jobs. */
@Configuration
@EnableAsync
@EnableScheduling
public class BackgroundWorkConfig {

    public static final String PASSWORD_RESET_EXECUTOR = "passwordResetExecutor";

    private static final Logger log = LoggerFactory.getLogger(BackgroundWorkConfig.class);

    /**
     * Its own small pool, so reset requests cannot use up threads or database connections that bookings need.
     * The queue is bounded: when a flood of requests fills it, further requests are dropped and counted.
     * The caller has already answered 202 either way, so dropping reveals nothing about the email.
     * On shutdown, queued requests are finished rather than lost.
     * <p>
     * Being an Executor bean, it makes Spring Boot skip its default executor, which
     * {@code spring.task.execution.mode: force} in application.yml keeps for any other background work.
     */
    @Bean(PASSWORD_RESET_EXECUTOR)
    ThreadPoolTaskExecutor passwordResetExecutor(ObjectProvider<TaskDecorator> taskDecorator) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("password-reset-");
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(100);
        executor.setRejectedExecutionHandler(new CountDroppedRequests());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        // Production defines no TaskDecorator; the tests add one that counts background tasks to wait for them.
        taskDecorator.ifAvailable(executor::setTaskDecorator);
        return executor;
    }

    /** Logs dropped requests at most once a minute, so a flood cannot fill the log with one line per request. */
    static final class CountDroppedRequests implements RejectedExecutionHandler {

        private static final long LOG_EVERY_MILLIS = Duration.ofMinutes(1).toMillis();

        private final AtomicLong droppedSinceLastLog = new AtomicLong();
        private final AtomicLong nextLogAtMillis = new AtomicLong();

        @Override
        public void rejectedExecution(Runnable task, ThreadPoolExecutor pool) {
            droppedSinceLastLog.incrementAndGet();
            long now = System.currentTimeMillis();
            long logAt = nextLogAtMillis.get();
            if (now >= logAt && nextLogAtMillis.compareAndSet(logAt, now + LOG_EVERY_MILLIS)) {
                log.warn("Password reset queue is full; dropped {} reset requests since the last warning",
                        droppedSinceLastLog.getAndSet(0));
            }
        }
    }
}
