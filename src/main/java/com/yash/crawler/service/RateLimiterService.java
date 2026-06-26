package com.yash.crawler.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Per-domain rate limiter using Redis sliding window.
 * Ensures the crawler is a polite citizen — caps requests to any single domain
 * (e.g., max 5 req/sec) to avoid IP bans or overloading target servers.
 *
 * Implementation: Uses Redis key per domain with a simple token-bucket-like approach.
 * Each request increments a counter keyed by domain + current time window.
 * If the counter exceeds the limit, the caller waits before proceeding.
 */
@Service
public class RateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterService.class);

    private static final String RATE_LIMIT_KEY_PREFIX = "ratelimit:";
    private static final Duration WINDOW_DURATION = Duration.ofSeconds(1);
    private static final long MAX_WAIT_MS = 5000; // Don't wait more than 5 seconds

    private final StringRedisTemplate redisTemplate;
    private final int rateLimitPerDomain;

    public RateLimiterService(StringRedisTemplate redisTemplate,
                              @Value("${crawler.defaults.rate-limit-per-domain}") int rateLimitPerDomain) {
        this.redisTemplate = redisTemplate;
        this.rateLimitPerDomain = rateLimitPerDomain;
    }

    /**
     * Acquires a permit to make a request to the given domain.
     * Blocks if the rate limit has been exceeded, waiting until the next window opens.
     *
     * @param domain the target domain (e.g., "en.wikipedia.org")
     */
    public void acquirePermit(String domain) {
        long startWait = System.currentTimeMillis();

        while (true) {
            long currentWindow = System.currentTimeMillis() / 1000; // 1-second windows
            String key = RATE_LIMIT_KEY_PREFIX + domain + ":" + currentWindow;

            Long currentCount = redisTemplate.opsForValue().increment(key);

            if (currentCount != null && currentCount == 1) {
                // First request in this window — set expiry
                redisTemplate.expire(key, WINDOW_DURATION.plusSeconds(1));
            }

            if (currentCount != null && currentCount <= rateLimitPerDomain) {
                // Under the limit — proceed
                return;
            }

            // Over the limit — wait and retry
            long waited = System.currentTimeMillis() - startWait;
            if (waited >= MAX_WAIT_MS) {
                log.warn("Rate limit wait exceeded {}ms for domain: {}. Proceeding anyway.", MAX_WAIT_MS, domain);
                return;
            }

            try {
                log.debug("Rate limited for domain: {}. Waiting 200ms...", domain);
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
