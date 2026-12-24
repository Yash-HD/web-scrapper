package com.yash.crawler.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yash.crawler.config.RedisScripts;
import com.yash.crawler.model.CrawlConfig;
import com.yash.crawler.model.Page;
import com.yash.crawler.model.RecentPage;
import com.yash.crawler.util.UrlNormalizer;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Holds the shared state of each crawl in Redis: its limits, progress and stopping point.
 *
 * Progress is stored as sets of URL hashes rather than plain counters. Adding the same URL
 * to a set twice changes nothing, so a redelivered message can never be counted twice.
 */
@Service
public class CrawlSessionService {

    public enum State { RUNNING, COMPLETED, STOPPED }

    public enum Outcome {
        INDEXED,
        FAILED,
        /** The website's robots.txt does not allow the page. */
        BLOCKED,
        /** Outside the crawl's limits. Not counted anywhere. */
        SKIPPED
    }

    private static final Duration SESSION_TTL = Duration.ofHours(24);
    private static final int RECENT_PAGES = 8;
    private static final int MAX_CACHED_CONFIGS = 100;

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    // A crawl's config never changes after it starts, so workers can keep it in memory
    private final Map<String, CrawlConfig> configCache = new ConcurrentHashMap<>();

    public CrawlSessionService(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /** Creates a crawl and returns its ID. */
    public String create(CrawlConfig config) {
        String crawlId = UUID.randomUUID().toString().substring(0, 8);
        redisTemplate.opsForValue().set(CrawlKeys.config(crawlId), toJson(config), SESSION_TTL);
        redisTemplate.opsForHash().putAll(CrawlKeys.stats(crawlId), Map.of(
                "state", State.RUNNING.name(),
                "startedAt", Instant.now().toString()));
        redisTemplate.expire(CrawlKeys.stats(crawlId), SESSION_TTL);
        redisTemplate.opsForValue().set(CrawlKeys.LATEST, crawlId, SESSION_TTL);
        return crawlId;
    }

    public Optional<String> latestCrawlId() {
        return Optional.ofNullable(redisTemplate.opsForValue().get(CrawlKeys.LATEST));
    }

    /** Returns the crawl's limits, or empty if the crawl does not exist or has expired. */
    public Optional<CrawlConfig> findConfig(String crawlId) {
        CrawlConfig cached = configCache.get(crawlId);
        if (cached != null) {
            return Optional.of(cached);
        }
        String json = redisTemplate.opsForValue().get(CrawlKeys.config(crawlId));
        if (json == null) {
            return Optional.empty();
        }
        CrawlConfig config = fromJson(json, CrawlConfig.class);
        if (configCache.size() >= MAX_CACHED_CONFIGS) {
            configCache.clear();
        }
        configCache.put(crawlId, config);
        return Optional.of(config);
    }

    public boolean isStopped(String crawlId) {
        return State.STOPPED.name().equals(
                redisTemplate.opsForHash().get(CrawlKeys.stats(crawlId), "state"));
    }

    /** Stops a running crawl. Queued URLs are discarded as workers reach them. */
    public void stop(String crawlId) {
        if (State.RUNNING.name().equals(redisTemplate.opsForHash().get(CrawlKeys.stats(crawlId), "state"))) {
            redisTemplate.opsForHash().putAll(CrawlKeys.stats(crawlId), Map.of(
                    "state", State.STOPPED.name(),
                    "finishedAt", Instant.now().toString()));
        }
    }

    /**
     * Reserves one of the crawl's page slots, so that parallel workers can't overshoot maxPages.
     *
     * @return false if every slot is taken
     */
    public boolean reservePage(String crawlId, String url, int maxPages) {
        Long reserved = redisTemplate.execute(
                RedisScripts.RESERVE_PAGE,
                List.of(CrawlKeys.reserved(crawlId)),
                UrlNormalizer.hash(url), String.valueOf(maxPages));
        return Long.valueOf(1).equals(reserved);
    }

    public boolean isCapReached(String crawlId, int maxPages) {
        Long reserved = redisTemplate.opsForSet().size(CrawlKeys.reserved(crawlId));
        return reserved != null && reserved >= maxPages;
    }

    /**
     * Marks URLs as pending and returns the ones that need a message.
     *
     * @param republishPending true when the page that links to these URLs is being processed
     *                         again. The earlier attempt may have died after marking URLs as pending
     *                         but before publishing them, so they are published again. A duplicate
     *                         message is harmless, but a missing one would lose the page.
     */
    public List<String> addPending(String crawlId, List<String> urls, boolean republishPending) {
        if (urls.isEmpty()) {
            return List.of();
        }
        List<String> args = new ArrayList<>(urls.size() + 1);
        args.add(republishPending ? "1" : "0");
        urls.forEach(url -> args.add(UrlNormalizer.hash(url)));

        List<?> positions = redisTemplate.execute(
                RedisScripts.FILTER_NEW_URLS,
                List.of(CrawlKeys.pending(crawlId), CrawlKeys.done(crawlId)),
                args.toArray());

        List<String> toPublish = new ArrayList<>();
        for (Object position : positions) {
            toPublish.add(urls.get(((Number) position).intValue() - 1));
        }
        return toPublish;
    }

    public void finishIndexed(String crawlId, Page page, String workerId) {
        RecentPage recent = new RecentPage(
                page.getUrl(), page.getTitle(), page.getDepth(), workerId, page.getCrawledAt());
        finish(crawlId, page.getUrl(), Outcome.INDEXED, workerId, toJson(recent));
    }

    public void finishWithoutPage(String crawlId, String url, Outcome outcome) {
        finish(crawlId, url, outcome, "", "");
    }

    private void finish(String crawlId, String url, Outcome outcome, String workerId, String recentJson) {
        redisTemplate.execute(
                RedisScripts.FINISH_URL,
                List.of(CrawlKeys.done(crawlId), CrawlKeys.pending(crawlId), CrawlKeys.reserved(crawlId),
                        CrawlKeys.stats(crawlId), CrawlKeys.workers(crawlId), CrawlKeys.recent(crawlId),
                        CrawlKeys.config(crawlId), CrawlKeys.INDEX_VERSION),
                UrlNormalizer.hash(url), outcome.name(), workerId, recentJson, Instant.now().toString(),
                String.valueOf(RECENT_PAGES), String.valueOf(SESSION_TTL.toSeconds()));
    }

    public Progress progress(String crawlId) {
        Map<String, String> stats = redisTemplate.<String, String>opsForHash().entries(CrawlKeys.stats(crawlId));
        Map<String, String> workers = redisTemplate.<String, String>opsForHash().entries(CrawlKeys.workers(crawlId));
        Long pending = redisTemplate.opsForSet().size(CrawlKeys.pending(crawlId));
        List<String> recent = redisTemplate.opsForList().range(CrawlKeys.recent(crawlId), 0, -1);

        return new Progress(
                stats.getOrDefault("state", State.STOPPED.name()),
                stats.get("startedAt"),
                stats.get("finishedAt"),
                Long.parseLong(stats.getOrDefault("indexed", "0")),
                Long.parseLong(stats.getOrDefault("failed", "0")),
                Long.parseLong(stats.getOrDefault("blocked", "0")),
                pending != null ? pending : 0,
                workers,
                recent == null ? List.of()
                        : recent.stream().map(json -> fromJson(json, RecentPage.class)).toList());
    }

    public record Progress(String state, String startedAt, String finishedAt, long indexed, long failed,
                           long blocked, long pending, Map<String, String> pagesByWorker, List<RecentPage> recentPages) {
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write crawl state", e);
        }
    }

    private <T> T fromJson(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not read crawl state", e);
        }
    }
}
