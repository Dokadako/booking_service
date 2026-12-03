package com.dokadako.booking.config;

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
     * The queue is bounded: when a flood of requests fills it, further requests are dropped with a warning.
     * The caller has already answered 202 either way, so dropping reveals nothing about the email.
     * On shutdown, queued requests are finished rather than lost.
     */
    @Bean(PASSWORD_RESET_EXECUTOR)
    ThreadPoolTaskExecutor passwordResetExecutor(ObjectProvider<TaskDecorator> taskDecorator) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("password-reset-");
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(100);
        executor.setRejectedExecutionHandler((task, pool) ->
                log.warn("Password reset queue is full; a reset request was dropped"));
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        taskDecorator.ifAvailable(executor::setTaskDecorator);
        return executor;
    }
}
