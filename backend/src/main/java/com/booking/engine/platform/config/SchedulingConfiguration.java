package com.booking.engine.platform.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Enables {@code @Scheduled} jobs such as the HELD-booking expiry. */
@Configuration
@EnableScheduling
public class SchedulingConfiguration {
}
