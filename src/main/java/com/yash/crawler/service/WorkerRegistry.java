package com.yash.crawler.service;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Set;

/** Tracks which workers are alive, using heartbeats stored in Redis. */
@Service
public class WorkerRegistry {

    private static final Duration OFFLINE_AFTER = Duration.ofSeconds(6);

    private final StringRedisTemplate redisTemplate;

    public WorkerRegistry(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public void heartbeat(String workerId) {
        redisTemplate.opsForZSet().add(CrawlKeys.WORKER_HEARTBEATS, workerId, System.currentTimeMillis());
    }

    public Set<String> onlineWorkers() {
        long cutoff = System.currentTimeMillis() - OFFLINE_AFTER.toMillis();
        Set<String> online = redisTemplate.opsForZSet()
                .rangeByScore(CrawlKeys.WORKER_HEARTBEATS, cutoff, Double.MAX_VALUE);
        return online != null ? online : Set.of();
    }
}
