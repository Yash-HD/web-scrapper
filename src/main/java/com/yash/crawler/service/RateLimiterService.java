package com.yash.crawler.service;

import com.yash.crawler.config.RedisScripts;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * Per-domain rate limiter, shared by all workers through Redis.
 *
 * It uses a sliding window: a sorted set holds the time of each request in the last second.
 * A fixed window (one counter per clock second) would allow a double burst around the
 * boundary between two seconds.
 */
@Service
public class RateLimiterService {

    private static final Duration WINDOW = Duration.ofSeconds(1);
    private static final Duration MAX_WAIT = Duration.ofSeconds(10);

    private final StringRedisTemplate redisTemplate;
    private final int rateLimitPerDomain;

    public RateLimiterService(StringRedisTemplate redisTemplate,
                              @Value("${crawler.defaults.rate-limit-per-domain}") int rateLimitPerDomain) {
        this.redisTemplate = redisTemplate;
        this.rateLimitPerDomain = rateLimitPerDomain;
    }

    /**
     * Waits for permission to send one request to the domain.
     *
     * @return false if no permit came up in time. The caller must not send the request.
     */
    public boolean acquirePermit(String domain) throws InterruptedException {
        long deadline = System.nanoTime() + MAX_WAIT.toNanos();
        String requestId = UUID.randomUUID().toString();

        while (true) {
            Long waitMs = redisTemplate.execute(
                    RedisScripts.RATE_LIMIT,
                    List.of("ratelimit:" + domain),
                    String.valueOf(rateLimitPerDomain), String.valueOf(WINDOW.toMillis()), requestId);
            if (waitMs == 0) {
                return true;
            }
            if (System.nanoTime() + Duration.ofMillis(waitMs).toNanos() > deadline) {
                return false;
            }
            Thread.sleep(waitMs);
        }
    }
}
