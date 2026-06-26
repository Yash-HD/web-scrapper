package com.yash.crawler.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Thread pool configuration for worker instances.
 * The ExecutorService handles concurrent fetch/parse tasks within a single worker.
 * 
 * Pool size should match RabbitMQ prefetch count so a worker doesn't pull
 * more messages than it can actively process (backpressure alignment).
 * 
 * Graceful shutdown: in-flight tasks are allowed to complete (up to 30s)
 * on shutdown signal, rather than abruptly dying mid-fetch.
 */
@Configuration
public class ExecutorConfig {

    private static final Logger log = LoggerFactory.getLogger(ExecutorConfig.class);

    @Value("${crawler.defaults.thread-pool-size}")
    private int threadPoolSize;

    private ExecutorService executorService;

    @Bean
    public ExecutorService crawlExecutorService() {
        executorService = Executors.newFixedThreadPool(threadPoolSize);
        log.info("Created crawl thread pool with {} threads", threadPoolSize);
        return executorService;
    }

    @PreDestroy
    public void shutdown() {
        if (executorService != null) {
            log.info("Shutting down crawl thread pool gracefully...");
            executorService.shutdown();
            try {
                // Allow in-flight tasks up to 30 seconds to complete
                if (!executorService.awaitTermination(30, TimeUnit.SECONDS)) {
                    log.warn("Thread pool did not terminate in 30s, forcing shutdown");
                    executorService.shutdownNow();
                }
            } catch (InterruptedException e) {
                executorService.shutdownNow();
                Thread.currentThread().interrupt();
            }
            log.info("Crawl thread pool shut down");
        }
    }
}
