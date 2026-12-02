package com.dokadako.booking.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;

/** Lets {@code @Async} methods, such as sending emails, run after the response instead of delaying it. */
@Configuration
@EnableAsync
class AsyncConfig {
}
