package com.yash.crawler.config;

import com.yash.crawler.service.WorkerIdentity;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.binder.jvm.ExecutorServiceMetrics;
import org.springframework.boot.actuate.autoconfigure.metrics.MeterRegistryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.util.concurrent.ExecutorService;

/** Labels every metric with the worker's name and reports how busy its crawl threads are. */
@Configuration
@Profile("worker")
public class MetricsConfig {

    @Bean
    public MeterRegistryCustomizer<MeterRegistry> workerNameTag(WorkerIdentity workerIdentity) {
        return registry -> registry.config().commonTags("worker", workerIdentity.id());
    }

    @Bean
    public MeterBinder crawlThreadMetrics(ExecutorService crawlExecutorService) {
        return new ExecutorServiceMetrics(crawlExecutorService, "crawl", Tags.empty());
    }
}
