package com.yash.crawler.service;

import com.yash.crawler.model.CrawlConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Collections;
import java.util.List;

/**
 * Stores and retrieves the active crawl configuration.
 * Config is persisted in Redis so all worker instances (across JVMs) can read it.
 *
 * This solves the problem of distributing crawl session parameters (maxDepth, allowedDomains, etc.)
 * to workers without requiring a shared database query on every message.
 */
@Service
public class CrawlConfigHolder {

    private static final Logger log = LoggerFactory.getLogger(CrawlConfigHolder.class);
    private static final String CONFIG_KEY = "crawl:active-config";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public CrawlConfigHolder(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Stores the crawl configuration in Redis for all workers to read.
     */
    public void setConfig(CrawlConfig config) {
        try {
            String json = objectMapper.writeValueAsString(config);
            redisTemplate.opsForValue().set(CONFIG_KEY, json);
            log.info("Stored crawl config in Redis: {}", config);
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize crawl config", e);
            throw new RuntimeException("Failed to store crawl config", e);
        }
    }

    /**
     * Retrieves the active crawl configuration from Redis.
     *
     * @return the active CrawlConfig, or a default config if none is set
     */
    public CrawlConfig getConfig() {
        String json = redisTemplate.opsForValue().get(CONFIG_KEY);
        if (json == null || json.isBlank()) {
            log.warn("No active crawl config found in Redis, returning defaults");
            return defaultConfig();
        }
        try {
            return objectMapper.readValue(json, CrawlConfig.class);
        } catch (JsonProcessingException e) {
            log.error("Failed to deserialize crawl config from Redis", e);
            return defaultConfig();
        }
    }

    /**
     * Returns the max depth from the active config.
     */
    public int getMaxDepth() {
        return getConfig().getMaxDepth();
    }

    /**
     * Returns the max pages from the active config.
     */
    public int getMaxPages() {
        return getConfig().getMaxPages();
    }

    /**
     * Returns the allowed domains from the active config.
     */
    public List<String> getAllowedDomains() {
        return getConfig().getAllowedDomains();
    }

    private CrawlConfig defaultConfig() {
        return new CrawlConfig(
                Collections.emptyList(),
                2,       // default maxDepth
                Collections.emptyList(),
                500      // default maxPages
        );
    }
}
