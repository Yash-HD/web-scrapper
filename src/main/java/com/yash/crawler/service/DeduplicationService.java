package com.yash.crawler.service;

import com.yash.crawler.util.UrlNormalizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Two-layer deduplication service — the central design point of this project.
 *
 * Layer 1 (Local, in-JVM): ConcurrentHashMap for fast first-pass check.
 *   - Prevents two threads in the SAME worker's thread pool from both passing
 *     the check for the same URL. putIfAbsent is atomic within the JVM.
 *
 * Layer 2 (Distributed, cross-worker): Redis SETNX as the source of truth.
 *   - Atomic at the Redis server level, so even if two different worker processes
 *     call it within microseconds of each other, only one gets true.
 *
 * Why both layers? A single ConcurrentHashMap is insufficient once you have
 * multiple worker processes — it solves thread-safety but not distributed-safety.
 * This is an intentional, defensible design decision (see PRD Section 5.2).
 */
@Service
public class DeduplicationService {

    private static final Logger log = LoggerFactory.getLogger(DeduplicationService.class);

    private static final String SEEN_KEY_PREFIX = "seen:";
    private static final Duration SEEN_TTL = Duration.ofHours(24);

    private final StringRedisTemplate redisTemplate;

    // Local in-JVM dedup map — fast-path optimization to avoid Redis round-trips
    // for URLs already seen by THIS worker instance
    private final ConcurrentHashMap<String, Boolean> localSeenMap = new ConcurrentHashMap<>();

    public DeduplicationService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * Checks if a URL has already been seen (crawled or claimed by any worker).
     *
     * @param url the raw URL to check
     * @return true if the URL has already been seen, false if this is the first claim
     */
    public boolean isAlreadySeen(String url) {
        String urlHash = UrlNormalizer.hash(url);

        // Layer 1: Local fast-path check
        if (localSeenMap.putIfAbsent(urlHash, Boolean.TRUE) != null) {
            log.debug("URL already seen (local cache): {}", url);
            return true;
        }

        // Layer 2: Distributed check via Redis SETNX
        // SET key value NX — only sets the key if it does not already exist
        Boolean wasSet = redisTemplate.opsForValue().setIfAbsent(
                SEEN_KEY_PREFIX + urlHash, "1", SEEN_TTL
        );

        if (Boolean.FALSE.equals(wasSet)) {
            // Another worker already claimed this URL
            log.debug("URL already seen (Redis SETNX): {}", url);
            return true;
        }

        log.debug("URL is new, claimed: {}", url);
        return false;
    }

    /**
     * Returns the number of URLs tracked in the local cache.
     * Useful for monitoring/debugging.
     */
    public int getLocalCacheSize() {
        return localSeenMap.size();
    }

    /**
     * Clears the local in-JVM cache. Does NOT affect Redis.
     * Used for testing or when starting a new crawl session.
     */
    public void clearLocalCache() {
        localSeenMap.clear();
    }
}
