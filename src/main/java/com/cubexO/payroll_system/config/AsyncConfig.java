package com.cubexO.payroll_system.config;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.time.Instant;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

@Slf4j
@Configuration
public class AsyncConfig {

    @Bean(name = "payrollTaskExecutor")
    public Executor payrollTaskExecutor(
            @Value("${payroll.executor.core-pool-size:2}") int corePoolSize,
            @Value("${payroll.executor.max-pool-size:4}") int maxPoolSize,
            @Value("${payroll.executor.queue-capacity:50}") int queueCapacity,
            @Value("${payroll.executor.await-termination-seconds:30}") int awaitTerminationSeconds,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        // Never hijack Tomcat HTTP threads with heavy CSV jobs when saturated; fail fast with 503.
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setThreadNamePrefix("payroll-worker-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(awaitTerminationSeconds);
        executor.initialize();

        meterRegistryProvider.ifAvailable(registry -> {
            Gauge.builder("payroll.executor.active.threads", executor, ThreadPoolTaskExecutor::getActiveCount)
                    .description("Active background payroll worker threads")
                    .register(registry);
            Gauge.builder("payroll.executor.queue.size", executor,
                            ex -> ex.getThreadPoolExecutor().getQueue().size())
                    .description("Queued payroll jobs awaiting worker execution")
                    .register(registry);
        });

        log.info("Payroll task executor initialized (core={}, max={}, queue={}) at {}",
                corePoolSize, maxPoolSize, queueCapacity, Instant.now());
        return executor;
    }

    @Bean(name = "notificationTaskExecutor")
    public Executor notificationTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(100);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setThreadNamePrefix("payroll-notify-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        executor.initialize();
        return executor;
    }
}
