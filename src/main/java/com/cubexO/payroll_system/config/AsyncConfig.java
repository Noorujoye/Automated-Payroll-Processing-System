package com.cubexO.payroll_system.config;

import lombok.extern.slf4j.Slf4j;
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
    public Executor payrollTaskExecutor() {

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2); // minimum 2 bg threads are always ready to handle if more than 2 files.
        executor.setMaxPoolSize(4); // if queue is full then max thread size increase to 4
        executor.setQueueCapacity(50); // in memory (RAM queue capacity)
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setThreadNamePrefix("payroll-worker-");
        executor.initialize();

        log.info("payroll task executor initialized: {}", Instant.now().toString());
        return executor;
    }
}

// if queue (size = 50) is full and 4 threads are also busy then http thread itself execute that task.