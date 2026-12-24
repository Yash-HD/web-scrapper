package com.yash.crawler.service;

import com.yash.crawler.config.RedisScripts;
import com.yash.crawler.repository.LinkGraphStore;
import com.yash.crawler.repository.LinkGraphStore.LinkGraph;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Recalculates PageRank once crawling has paused.
 *
 * Every indexed page raises a version number in Redis. All workers compare it with the version that
 * was last ranked, and a Redis lock lets one of them do the work. If that worker dies, the lock
 * expires, the versions still differ, and another worker does it. No event can get lost.
 */
@Component
@Profile("worker")
public class PageRankJob {

    private static final Logger log = LoggerFactory.getLogger(PageRankJob.class);
    private static final Duration LOCK_TTL = Duration.ofMinutes(5);

    private final StringRedisTemplate redisTemplate;
    private final LinkGraphStore linkGraphStore;
    private final CrawlMetrics metrics;

    private String versionAtLastCheck;

    public PageRankJob(StringRedisTemplate redisTemplate, LinkGraphStore linkGraphStore, CrawlMetrics metrics) {
        this.redisTemplate = redisTemplate;
        this.linkGraphStore = linkGraphStore;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${crawler.pagerank-check-interval-ms}")
    public void runIfNeeded() {
        try {
            String version = redisTemplate.opsForValue().get(CrawlKeys.INDEX_VERSION);
            boolean crawlingPaused = version != null && version.equals(versionAtLastCheck);
            versionAtLastCheck = version;
            if (crawlingPaused && !version.equals(rankedVersion())) {
                runLocked(version);
            }
        } catch (RuntimeException e) {
            log.warn("Could not update PageRank, trying again later: {}", e.getMessage());
        }
    }

    private void runLocked(String version) {
        String token = UUID.randomUUID().toString();
        Boolean locked = redisTemplate.opsForValue().setIfAbsent(CrawlKeys.PAGERANK_LOCK, token, LOCK_TTL);
        if (!Boolean.TRUE.equals(locked)) {
            return;
        }
        try {
            // Another worker may have finished between the first check and taking the lock
            if (!version.equals(rankedVersion())) {
                updatePageRanks();
                redisTemplate.opsForValue().set(CrawlKeys.RANKED_VERSION, version);
            }
        } finally {
            redisTemplate.execute(RedisScripts.RELEASE_CLAIM, List.of(CrawlKeys.PAGERANK_LOCK), token);
        }
    }

    void updatePageRanks() {
        Timer.Sample sample = metrics.startTimer();
        LinkGraph graph = linkGraphStore.loadGraph();
        double[] pageRanks = PageRankCalculator.calculate(graph.links());

        // Stored as a multiple of the average, because a share of 1 shrinks as more pages are added
        for (int i = 0; i < pageRanks.length; i++) {
            pageRanks[i] *= pageRanks.length;
        }
        linkGraphStore.savePageRanks(graph.urlHashes(), pageRanks);
        metrics.pageRankUpdated(sample);
        log.info("Updated PageRank of {} pages", pageRanks.length);
    }

    private String rankedVersion() {
        return redisTemplate.opsForValue().get(CrawlKeys.RANKED_VERSION);
    }
}
