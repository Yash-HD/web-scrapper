package com.yash.crawler.service;

import com.yash.crawler.service.CrawlSessionService.Outcome;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.Map;

/**
 * The crawler's own metrics, which Prometheus reads from /actuator/prometheus.
 *
 * They are all created at startup, so that every graph starts at zero instead of missing the first
 * events. Labels only have a few fixed values: a label such as the URL would create a new time
 * series for every page.
 */
@Component
@Profile("worker")
public class CrawlMetrics {

    private final MeterRegistry registry;
    private final Map<Outcome, Counter> urls = new EnumMap<>(Outcome.class);
    private final Timer fetchTime;
    private final Timer rateLimitWait;
    private final Timer pageRankTime;
    private final Counter retried;
    private final Counter deadLettered;

    public CrawlMetrics(MeterRegistry registry) {
        this.registry = registry;
        for (Outcome outcome : Outcome.values()) {
            urls.put(outcome, Counter.builder("crawler.urls")
                    .description("Finished URLs by outcome")
                    .tag("outcome", outcome.name().toLowerCase())
                    .register(registry));
        }
        fetchTime = Timer.builder("crawler.fetch")
                .description("Time to download and parse a page, including retries")
                .publishPercentileHistogram()
                .register(registry);
        rateLimitWait = Timer.builder("crawler.rate.limit.wait")
                .description("Time a page waited for its website's rate limit")
                .register(registry);
        pageRankTime = Timer.builder("crawler.pagerank")
                .description("Time to recalculate PageRank")
                .register(registry);
        retried = Counter.builder("crawler.messages.retried")
                .description("Messages sent to the retry queue")
                .register(registry);
        deadLettered = Counter.builder("crawler.messages.dead.lettered")
                .description("Messages given up on")
                .register(registry);
    }

    public Timer.Sample startTimer() {
        return Timer.start(registry);
    }

    public void urlFinished(Outcome outcome) {
        urls.get(outcome).increment();
    }

    public void fetched(Timer.Sample sample) {
        sample.stop(fetchTime);
    }

    public void waitedForRateLimit(Timer.Sample sample) {
        sample.stop(rateLimitWait);
    }

    public void pageRankUpdated(Timer.Sample sample) {
        sample.stop(pageRankTime);
    }

    public void messageRetried() {
        retried.increment();
    }

    public void messageDeadLettered() {
        deadLettered.increment();
    }
}
