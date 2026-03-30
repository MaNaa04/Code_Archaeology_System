package com.codearcheology.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.annotation.Value;
import java.util.concurrent.Executor;

@Configuration
@EnableAsync
public class AsyncConfig {

    @Value("${spring.task.execution.pool.core-size:4}")
    private int taskCoreSize;

    @Value("${spring.task.execution.pool.max-size:8}")
    private int taskMaxSize;

    @Value("${spring.task.execution.pool.queue-capacity:200}")
    private int taskQueueCapacity;

    @Value("${ingestion.diff.threads:6}")
    private int diffThreads;

    @Value("${ingestion.diff.queue-capacity:200}")
    private int diffQueueCapacity;

    @Value("${ingestion.linking.threads:4}")
    private int linkingThreads;

    @Value("${ingestion.linking.queue-capacity:200}")
    private int linkingQueueCapacity;

    @Bean(name = "taskExecutor")
    public Executor taskExecutor() {

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(taskCoreSize);
        executor.setMaxPoolSize(taskMaxSize);
        executor.setQueueCapacity(taskQueueCapacity);
        executor.setThreadNamePrefix("GitWorker-");
        executor.initialize();

        return executor;
    }

    @Bean(name = "diffExecutor")
    public Executor diffExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(diffThreads);
        executor.setMaxPoolSize(diffThreads);
        executor.setQueueCapacity(diffQueueCapacity);
        executor.setThreadNamePrefix("DiffWorker-");
        executor.initialize();
        return executor;
    }

    @Bean(name = "linkingExecutor")
    public Executor linkingExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(linkingThreads);
        executor.setMaxPoolSize(linkingThreads);
        executor.setQueueCapacity(linkingQueueCapacity);
        executor.setThreadNamePrefix("LinkingWorker-");
        executor.initialize();
        return executor;
    }
}
